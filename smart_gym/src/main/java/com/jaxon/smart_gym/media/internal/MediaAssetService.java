package com.jaxon.smart_gym.media.internal;

import static com.jaxon.smart_gym.admin.internal.repository.AdminStore.*;

import java.io.ByteArrayInputStream;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.common.storage.ObjectStorage;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;

/** 目录封面上传、关联与回收；新增用途时须同时扩展清理引用检查。 */
@Service
public class MediaAssetService {
    private static final Logger log = LoggerFactory.getLogger(MediaAssetService.class);
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final AdminStore admins;
    private final ObjectProvider<ObjectStorage> storageProvider;
    private final MinioStorageProperties properties;
    private final ImageUploadValidator validator;
    private final TransactionTemplate tx;

    public MediaAssetService(JdbcTemplate jdbc, AdminStore admins, ObjectProvider<ObjectStorage> storageProvider,
            MinioStorageProperties properties, ImageUploadValidator validator, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.admins = admins;
        this.storageProvider = storageProvider;
        this.properties = properties;
        this.validator = validator;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public UploadedImage upload(long actor, MultipartFile file, String purpose, String trace) {
        ObjectStorage storage = storage();
        CoverTarget target = CoverTarget.forPurpose(purpose);
        var image = validator.validate(file);
        var date = LocalDate.now(ZoneOffset.UTC);
        String key = target.directory + "/" + date.getYear() + "/" + String.format("%02d", date.getMonthValue())
                + "/" + UUID.randomUUID() + "." + image.extension();
        // 先落库，上传超时、进程退出时仍有对象清单可供清理；不在数据库锁中访问 MinIO。
        long id = Objects.requireNonNull(tx.execute(status -> {
            admins.lockOperator(actor);
            var keys = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                var statement = connection.prepareStatement("""
                        INSERT INTO media_asset(bucket,object_key,original_filename,content_type,size_bytes,width,height,purpose,uploaded_by)
                        VALUES (?,?,?,?,?,?,?,?,?)
                        """, Statement.RETURN_GENERATED_KEYS);
                statement.setString(1, properties.getBucket());
                statement.setString(2, key);
                statement.setString(3, image.filename());
                statement.setString(4, image.contentType());
                statement.setLong(5, image.bytes().length);
                statement.setInt(6, image.width());
                statement.setInt(7, image.height());
                statement.setString(8, purpose);
                statement.setLong(9, actor);
                return statement;
            }, keys);
            return Objects.requireNonNull(keys.getKey()).longValue();
        }));
        try {
            storage.putObject(key, new ByteArrayInputStream(image.bytes()), image.bytes().length, image.contentType());
            String url = storage.presignGet(key);
            Instant expires = expiresAt();
            tx.executeWithoutResult(status -> {
                admins.lockOperator(actor);
                if (jdbc.update("UPDATE media_asset SET status='READY' WHERE id=? AND status='UPLOADING'", id) != 1) {
                    throw conflict("MEDIA_UNAVAILABLE", "图片已失效，请重新上传");
                }
                admins.audit(actor, "UPLOAD_IMAGE", "MEDIA_ASSET", Long.toString(id), trace,
                        Map.of("purpose", purpose, "sizeBytes", image.bytes().length));
            });
            return new UploadedImage(id, purpose, image.contentType(), image.bytes().length, image.width(), image.height(), url, expires);
        } catch (RuntimeException failure) {
            // 失败对象登记为待删除；立即补偿失败时，定时清理仍会重试。
            try {
                tx.executeWithoutResult(status -> jdbc.update(
                        "UPDATE media_asset SET status='DELETE_PENDING' WHERE id=? AND status='UPLOADING'", id));
                cleanOne(id);
            } catch (RuntimeException cleanupFailure) {
                log.warn("图片上传补偿待重试，assetId={}", id);
            }
            throw failure;
        }
    }

    public Cover bindEquipment(long actor, long equipmentId, Long assetId, String trace) {
        return bindCover(actor, CoverTarget.EQUIPMENT, equipmentId, assetId, trace);
    }

    public Cover bindCover(long actor, CoverTarget target, long itemId, Long assetId, String trace) {
        if (assetId != null) storage();
        tx.executeWithoutResult(status -> {
            admins.lockOperator(actor);
            var rows = jdbc.query("SELECT cover_asset_id FROM " + target.table + " WHERE id=? FOR UPDATE",
                    (rs, row) -> rs.getObject(1, Long.class), itemId);
            if (rows.isEmpty()) throw missing(target.label + "不存在");
            Long previous = rows.getFirst();
            if (assetId != null) {
                // 清理程序也先锁资源；被领取清理的资源无法再次绑定。
                var assets = jdbc.query("SELECT status,purpose,bucket FROM media_asset WHERE id=? FOR UPDATE",
                        (rs, row) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}, assetId);
                if (assets.isEmpty()) throw missing("图片资源不存在");
                var asset = assets.getFirst();
                if (!"READY".equals(asset[0]) || !target.purpose.equals(asset[1]) || !properties.getBucket().equals(asset[2])) {
                    throw conflict("MEDIA_UNAVAILABLE", "图片不可用，请重新上传");
                }
            }
            if (Objects.equals(previous, assetId) && target != CoverTarget.EXERCISES) return;
            // 管理封面后退出旧 thumbnail_url 兼容路径，移除图片时也不会恢复旧图。
            jdbc.update("UPDATE " + target.table + " SET cover_asset_id=?"
                    + (target == CoverTarget.EXERCISES ? ",thumbnail_url=NULL" : "") + " WHERE id=?", assetId, itemId);
            var details = new HashMap<String, Object>();
            details.put("beforeAssetId", previous);
            details.put("afterAssetId", assetId);
            admins.audit(actor, assetId == null ? "REMOVE_" + target.purpose : "SET_" + target.purpose,
                    target.name(), Long.toString(itemId), trace, details);
        });
        // 旧图先保留，下一次清理检查无引用后删除；切换关联不依赖存储删除成功。
        return assetId == null ? Cover.EMPTY : covers(java.util.List.of(assetId)).getOrDefault(assetId, Cover.EMPTY);
    }

    public Map<Long, Cover> covers(Collection<Long> ids) {
        if (ids.isEmpty() || !properties.isEnabled() || storageProvider.getIfAvailable() == null) return Map.of();
        var cleanIds = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (cleanIds.isEmpty()) return Map.of();
        var result = new HashMap<Long, Cover>();
        named.query("SELECT id,object_key FROM media_asset WHERE id IN (:ids) AND status='READY' AND bucket=:bucket",
                Map.of("ids", cleanIds, "bucket", properties.getBucket()), rs -> {
                    long id = rs.getLong("id");
                    result.put(id, new Cover(storage().presignGet(rs.getString("object_key")), expiresAt()));
                });
        return result;
    }

    // 24 小时保留期也覆盖已上传但未关联、上传中途退出的资源。每批最多 50 个。
    @Scheduled(scheduler = "mediaCleanupScheduler", fixedDelayString = "${smartgym.storage.media.cleanup-delay:900000}", initialDelayString = "${smartgym.storage.media.cleanup-initial-delay:60000}")
    public void cleanupUnused() {
        if (!properties.isEnabled() || storageProvider.getIfAvailable() == null) return;
        try {
            var ids = jdbc.queryForList("""
                    SELECT m.id FROM media_asset m WHERE m.bucket=? AND
                      (m.status='DELETE_PENDING' OR (m.status IN ('READY','UPLOADING') AND m.created_at < UTC_TIMESTAMP(3) - INTERVAL 24 HOUR))
                      AND NOT EXISTS (SELECT 1 FROM equipment e WHERE e.cover_asset_id=m.id)
                      AND NOT EXISTS (SELECT 1 FROM exercise e WHERE e.cover_asset_id=m.id)
                      AND NOT EXISTS (SELECT 1 FROM food f WHERE f.cover_asset_id=m.id)
                    ORDER BY m.id LIMIT 50
                    """, Long.class, properties.getBucket());
            for (long id : ids) {
                try { cleanOne(id); }
                catch (RuntimeException failure) { log.warn("图片清理待重试，assetId={}", id); }
            }
        } catch (RuntimeException failure) {
            log.warn("图片清理暂不可用，将在下一轮重试");
        }
    }

    private void cleanOne(long id) {
        String key = tx.execute(status -> {
            var assets = jdbc.query("SELECT object_key,bucket,status,created_at < UTC_TIMESTAMP(3) - INTERVAL 24 HOUR AS expired FROM media_asset WHERE id=? FOR UPDATE",
                    (rs, row) -> new CleanupAsset(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBoolean(4)), id);
            if (assets.isEmpty()) return null;
            var asset = assets.getFirst();
            if (!properties.getBucket().equals(asset.bucket()) || "DELETED".equals(asset.status())) return null;
            if (!"DELETE_PENDING".equals(asset.status()) && !asset.expired()) return null;
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT (EXISTS (SELECT 1 FROM equipment WHERE cover_asset_id=?) OR EXISTS (SELECT 1 FROM exercise WHERE cover_asset_id=?) OR EXISTS (SELECT 1 FROM food WHERE cover_asset_id=?))", Boolean.class, id, id, id))) return null;
            jdbc.update("UPDATE media_asset SET status='DELETE_PENDING' WHERE id=?", id);
            return asset.key();
        });
        if (key == null) return;
        // 状态已提交，任何新的绑定都会被拒绝；重复删除同一 key 是幂等的。
        storage().deleteObject(key);
        tx.executeWithoutResult(status -> jdbc.update(
                "UPDATE media_asset SET status='DELETED',deleted_at=UTC_TIMESTAMP(3) WHERE id=? AND status='DELETE_PENDING'", id));
    }

    // 枚举限定动态 SQL 的表名，禁止把请求中的目录名直接拼入 SQL。
    public enum CoverTarget {
        EQUIPMENT("equipment", "equipment", "器械", "EQUIPMENT_COVER"),
        EXERCISES("exercise", "exercises", "动作", "EXERCISE_COVER"),
        FOODS("food", "foods", "食物", "FOOD_COVER");

        final String table, directory, label, purpose;
        CoverTarget(String table, String directory, String label, String purpose) {
            this.table = table; this.directory = directory; this.label = label; this.purpose = purpose;
        }
        static CoverTarget forPurpose(String purpose) {
            for (var target : values()) if (target.purpose.equals(purpose)) return target;
            throw invalid("图片用途必须为 EQUIPMENT_COVER、EXERCISE_COVER 或 FOOD_COVER");
        }
        public static CoverTarget forCatalog(String catalog) {
            for (var target : values()) if (target.name().equals(catalog)) return target;
            throw invalid("该目录不支持封面图片");
        }
    }

    private ObjectStorage storage() {
        var storage = storageProvider.getIfAvailable();
        if (!properties.isEnabled() || storage == null) {
            throw new BusinessException("STORAGE_DISABLED", "图片存储功能未启用", HttpStatus.SERVICE_UNAVAILABLE);
        }
        return storage;
    }
    private Instant expiresAt() { return Instant.now().plusSeconds(Math.max(1, properties.getPresignedUrlExpiry().toSeconds() - 1)); }
    private record CleanupAsset(String key, String bucket, String status, boolean expired) {}
    public record Cover(String coverUrl, Instant coverUrlExpiresAt) {
        public static final Cover EMPTY = new Cover(null, null);
    }
    public record UploadedImage(long assetId, String purpose, String contentType, long sizeBytes, int width, int height,
            String previewUrl, Instant previewUrlExpiresAt) {}
}
