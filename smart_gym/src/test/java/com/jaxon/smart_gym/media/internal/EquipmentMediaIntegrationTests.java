package com.jaxon.smart_gym.media.internal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.List;
import javax.imageio.ImageIO;
import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.jaxon.smart_gym.nutrition.internal.controller.FoodController;
import com.jaxon.smart_gym.nutrition.internal.service.FoodCatalogService;
import com.jaxon.smart_gym.nutrition.internal.mapper.FoodMapper;
import com.jaxon.smart_gym.profile.internal.mapper.AllergenMapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.validation.beanvalidation.MethodValidationPostProcessor;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.annotation.DbType;
import com.jaxon.smart_gym.admin.internal.controller.AdminMediaController;
import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.admin.internal.service.AdminCatalogService;
import com.jaxon.smart_gym.agent.internal.mapper.WorkoutCatalogLockMapper;
import com.jaxon.smart_gym.agent.internal.service.WorkoutCatalogLockService;
import com.jaxon.smart_gym.common.exception.*;
import com.jaxon.smart_gym.common.storage.ObjectStorage;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageProperties;
import com.jaxon.smart_gym.identity.internal.security.*;
import com.jaxon.smart_gym.training.internal.controller.TrainingCatalogController;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;
import com.jaxon.smart_gym.training.internal.service.TrainingCatalogService;
import jakarta.servlet.Filter;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringJUnitWebConfig(EquipmentMediaIntegrationTests.Config.class)
class EquipmentMediaIntegrationTests {
    private static final long ADMIN = 98801, MEMBER = 98802;
    private static final String ROOT = "/api/v1/admin";
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("equipment_media_test").withCommand("--skip-log-bin");
    @Autowired JdbcTemplate jdbc;
    @Autowired WebApplicationContext context;
    @Autowired ObjectStorage storage;
    @Autowired MinioStorageProperties properties;
    @Autowired MediaAssetService media;
    @Autowired AdminCatalogService catalog;
    @Autowired JsonMapper json;
    MockMvc mvc;
    long equipmentId;

    @BeforeEach void setUp() {
        reset(storage);
        properties.setEnabled(true);
        when(storage.putObject(anyString(), any(), anyLong(), anyString())).thenAnswer(call ->
                new ObjectStorage.StoredObject(properties.getBucket(), call.getArgument(0), "etag"));
        when(storage.presignGet(anyString())).thenAnswer(call -> "http://images.invalid/" + call.getArgument(0));
        jdbc.update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (?, 'media_admin','hash','图片管理员'), (?, 'media_member','hash','会员')", ADMIN, MEMBER);
        jdbc.update("DELETE FROM sys_user_role WHERE user_id IN (?,?)", ADMIN, MEMBER);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code='ADMIN'", ADMIN);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE code='MEMBER'", MEMBER);
        jdbc.update("UPDATE equipment SET cover_asset_id=NULL WHERE name='图片验收哑铃'");
        jdbc.update("UPDATE exercise SET cover_asset_id=NULL WHERE name='封面验收动作'");
        jdbc.update("UPDATE food SET cover_asset_id=NULL WHERE name='封面验收食物'");
        jdbc.update("DELETE FROM exercise WHERE name='封面验收动作'");
        jdbc.update("DELETE FROM food WHERE name='封面验收食物'");
        jdbc.update("DELETE FROM media_asset WHERE uploaded_by=?", ADMIN);
        jdbc.update("DELETE FROM audit_log WHERE user_id=?", ADMIN);
        jdbc.update("DELETE FROM equipment WHERE name='图片验收哑铃'");
        jdbc.update("INSERT INTO equipment(name,category) VALUES ('图片验收哑铃','FREE_WEIGHT')");
        equipmentId = jdbc.queryForObject("SELECT id FROM equipment WHERE name='图片验收哑铃'", Long.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test void permissionsAndMissingInputsAreEnforcedBeforeStorage() throws Exception {
        mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "EQUIPMENT_COVER"))
                .andExpect(status().isUnauthorized());
        mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "EQUIPMENT_COVER").header("Authorization", "Bearer member"))
                .andExpect(status().isForbidden());
        mvc.perform(multipart(ROOT + "/media/images").param("purpose", "EQUIPMENT_COVER").header("Authorization", "Bearer admin"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "UNSUPPORTED_COVER").header("Authorization", "Bearer admin"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(put(coverPath()).header("Authorization", "Bearer member").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":1}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete(coverPath()).header("Authorization", "Bearer member")).andExpect(status().isForbidden());
        mvc.perform(put(coverPath()).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":0}"))
                .andExpect(status().isUnprocessableContent());
        verifyNoInteractions(storage);
        assertEquals(0, countAssets());
    }

    @Test void uploadBindReadReplaceAndRemoveKeepTheAssociationAndAudit() throws Exception {
        long first = upload();
        setCover(first, 200);
        mvc.perform(get("/api/v1/equipment/" + equipmentId).header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverAssetId").value(first))
                .andExpect(jsonPath("$.data.coverUrl").isString()).andExpect(jsonPath("$.data.coverUrlExpiresAt").isString());
        mvc.perform(get("/api/v1/equipment").param("pageSize", "100").header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[?(@.id == " + equipmentId + ")].coverAssetId").value(org.hamcrest.Matchers.contains((int) first)));
        var row = catalog.list(AdminCatalogService.Catalog.EQUIPMENT, "图片验收哑铃", null, 1, 20).items().getFirst();
        assertEquals(first, row.coverAssetId());
        assertNotNull(row.coverUrl());
        long second = upload();
        assertNotEquals(key(first), key(second), "替换必须使用全新对象路径");
        setCover(second, 200);
        assertEquals(second, currentCover());
        verify(storage, never()).deleteObject(anyString());
        mvc.perform(delete(coverPath()).header("Authorization", "Bearer admin"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverAssetId").isEmpty());
        mvc.perform(delete(coverPath()).header("Authorization", "Bearer admin")).andExpect(status().isOk());
        assertNull(currentCover());
        mvc.perform(get("/api/v1/equipment/" + equipmentId).header("Authorization", "Bearer member"))
                .andExpect(jsonPath("$.data.coverUrl").isEmpty());
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE user_id=?", Integer.class, ADMIN));
    }

    @Test void invalidOrUnavailableAssetNeverReplacesExistingCover() throws Exception {
        long first = upload(); setCover(first, 200);
        setCover(99999999, 404);
        long other = upload();
        jdbc.update("UPDATE media_asset SET status='DELETE_PENDING' WHERE id=?", other);
        setCover(other, 409);
        jdbc.update("UPDATE media_asset SET status='READY',purpose='OTHER' WHERE id=?", other);
        setCover(other, 409);
        assertEquals(first, currentCover());
        assertEquals("READY", state(first));
    }

    @Test void storageDisabledLeavesQueriesAndRemovalUsable() throws Exception {
        long first = upload(); setCover(first, 200);
        properties.setEnabled(false);
        mvc.perform(get("/api/v1/equipment/" + equipmentId).header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverAssetId").value(first))
                .andExpect(jsonPath("$.data.coverUrl").isEmpty());
        mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "EQUIPMENT_COVER").header("Authorization", "Bearer admin"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STORAGE_DISABLED"));
        mvc.perform(delete(coverPath()).header("Authorization", "Bearer admin")).andExpect(status().isOk());
        assertNull(currentCover());
    }

    @Test void cleanupProtectsReferencedAndRecentFilesAndRetriesFailedDeletion() throws Exception {
        long referenced = upload(); setCover(referenced, 200);
        long recent = upload();
        long old = upload();
        jdbc.update("UPDATE media_asset SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id IN (?,?)", referenced, old);
        doThrow(new BusinessException("STORAGE_UNAVAILABLE", "模拟存储失败")).when(storage).deleteObject(key(old));
        media.cleanupUnused();
        assertEquals("DELETE_PENDING", state(old));
        assertEquals("READY", state(referenced));
        assertEquals("READY", state(recent));
        setCover(old, 409);
        doNothing().when(storage).deleteObject(key(old));
        media.cleanupUnused();
        assertEquals("DELETED", state(old));
        assertNotNull(jdbc.queryForObject("SELECT deleted_at FROM media_asset WHERE id=?", java.sql.Timestamp.class, old));
        verify(storage, never()).deleteObject(key(referenced));
        verify(storage, never()).deleteObject(key(recent));
    }

    @Test void cleanupClaimRejectsConcurrentBindingBeforeRemoteDeleteFinishes() throws Exception {
        long asset = upload();
        jdbc.update("UPDATE media_asset SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id=?", asset);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
            return null;
        }).when(storage).deleteObject(key(asset));
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var cleanup = executor.submit(media::cleanupUnused);
            try {
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals("DELETE_PENDING", state(asset));
                setCover(asset, 409);
                assertNull(currentCover());
            } finally { release.countDown(); }
            cleanup.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals("DELETED", state(asset));
    }

    @Test void failedUploadIsCompensatedAndInterruptedUploadsAreReclaimed() throws Exception {
        when(storage.putObject(anyString(), any(), anyLong(), anyString())).thenThrow(
                new BusinessException("STORAGE_UNAVAILABLE", "模拟上传超时", org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
        mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "EQUIPMENT_COVER").header("Authorization", "Bearer admin"))
                .andExpect(status().isServiceUnavailable());
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM media_asset WHERE uploaded_by=?", String.class, ADMIN));
        verify(storage).deleteObject(anyString());
        jdbc.update("UPDATE media_asset SET status='UPLOADING',deleted_at=NULL,created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE uploaded_by=?", ADMIN);
        media.cleanupUnused();
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM media_asset WHERE uploaded_by=?", String.class, ADMIN));
    }

    @Test void roleRevokedDuringUploadDoesNotPublishAsset() throws Exception {
        when(storage.putObject(anyString(), any(), anyLong(), anyString())).thenAnswer(call -> {
            jdbc.update("DELETE FROM sys_user_role WHERE user_id=?", ADMIN);
            return new ObjectStorage.StoredObject(properties.getBucket(), call.getArgument(0), "etag");
        });
        mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "EQUIPMENT_COVER").header("Authorization", "Bearer admin"))
                .andExpect(status().isForbidden());
        assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM media_asset WHERE uploaded_by=?", String.class, ADMIN));
        assertNull(currentCover());
    }

    @ParameterizedTest
    @CsvSource({"EXERCISES,exercise,EXERCISE_COVER,exercises,封面验收动作", "FOODS,food,FOOD_COVER,foods,封面验收食物"})
    void catalogCoversSupportUploadReplaceReadRemoveAndSafeCleanup(String kind, String table, String purpose, String path, String name) throws Exception {
        jdbc.update("INSERT INTO " + table + " (name" + (table.equals("exercise") ? ",difficulty" : "") + ") VALUES (?" + (table.equals("exercise") ? ",'BEGINNER'" : "") + ")", name);
        long item = jdbc.queryForObject("SELECT id FROM " + table + " WHERE name=?", Long.class, name);
        String coverPath = ROOT + "/catalog/" + kind + "/" + item + "/cover";
        String body = mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", purpose).header("Authorization", "Bearer admin"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.purpose").value(purpose)).andReturn().getResponse().getContentAsString();
        long asset = json.readTree(body).path("data").path("assetId").asLong();
        assertTrue(key(asset).startsWith(path + "/"));
        mvc.perform(put(coverPath).header("Authorization", "Bearer member").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":" + asset + "}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(coverPath).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":" + asset + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverAssetId").value(asset));
        mvc.perform(get("/api/v1/" + path + "/" + item).header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverAssetId").value(asset)).andExpect(jsonPath("$.data.coverUrl").isString());
        mvc.perform(get("/api/v1/" + path).param("keyword", name).header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].coverAssetId").value(asset));
        var row = catalog.list(AdminCatalogService.Catalog.valueOf(kind), name, null, 1, 20).items().getFirst();
        assertEquals(asset, row.coverAssetId()); assertNotNull(row.coverUrl());
        // 图片用途不匹配不能绑定，原图仍有效。
        long equipmentAsset = upload();
        mvc.perform(put(coverPath).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":" + equipmentAsset + "}"))
                .andExpect(status().isConflict());
        jdbc.update("UPDATE media_asset SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id=?", asset);
        media.cleanupUnused();
        assertEquals("READY", state(asset)); verify(storage, never()).deleteObject(key(asset));
        // 替换后回收旧图，保留新图；关闭存储仍能查询与移除。
        String nextBody = mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", purpose).header("Authorization", "Bearer admin"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        long next = json.readTree(nextBody).path("data").path("assetId").asLong();
        mvc.perform(put(coverPath).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON).content("{\"assetId\":" + next + "}"))
                .andExpect(status().isOk());
        media.cleanupUnused(); assertEquals("DELETED", state(asset)); assertEquals("READY", state(next));
        properties.setEnabled(false);
        mvc.perform(get("/api/v1/" + path + "/" + item).header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverUrl").isEmpty());
        mvc.perform(delete(coverPath).header("Authorization", "Bearer admin")).andExpect(status().isOk());
        properties.setEnabled(true);
        jdbc.update("UPDATE media_asset SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id=?", next);
        media.cleanupUnused(); assertEquals("DELETED", state(next));
        mvc.perform(get("/api/v1/" + path + "/" + item).header("Authorization", "Bearer member"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.coverUrl").isEmpty());
    }

    @Test void legacyExerciseThumbnailIsCompatibleAndCanBeRemovedAndUnsupportedCatalogRejected() throws Exception {
        jdbc.update("INSERT INTO exercise(name,difficulty,thumbnail_url) VALUES ('封面验收动作','BEGINNER','https://images.invalid/legacy.png')");
        long id = jdbc.queryForObject("SELECT id FROM exercise WHERE name='封面验收动作'", Long.class);
        mvc.perform(get("/api/v1/exercises/" + id).header("Authorization", "Bearer member"))
                .andExpect(jsonPath("$.data.thumbnailUrl").value("https://images.invalid/legacy.png"));
        mvc.perform(delete(ROOT + "/catalog/EXERCISES/" + id + "/cover").header("Authorization", "Bearer admin"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/exercises/" + id).header("Authorization", "Bearer member"))
                .andExpect(jsonPath("$.data.thumbnailUrl").isEmpty());
        mvc.perform(delete(ROOT + "/catalog/MUSCLES/1/cover").header("Authorization", "Bearer admin"))
                .andExpect(status().isUnprocessableContent());
    }

    private String coverPath() { return ROOT + "/catalog/EQUIPMENT/" + equipmentId + "/cover"; }
    private void setCover(long id, int expected) throws Exception {
        mvc.perform(put(coverPath()).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON)
                .content("{\"assetId\":" + id + "}")).andExpect(status().is(expected));
    }
    private long upload() throws Exception {
        String body = mvc.perform(multipart(ROOT + "/media/images").file(png()).param("purpose", "EQUIPMENT_COVER").header("Authorization", "Bearer admin"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.width").value(32)).andExpect(jsonPath("$.data.height").value(24))
                .andExpect(jsonPath("$.data.contentType").value("image/png")).andReturn().getResponse().getContentAsString();
        return json.readTree(body).path("data").path("assetId").asLong();
    }
    private MockMultipartFile png() throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB), "png", output);
        return new MockMultipartFile("file", "器械.png", "image/png", output.toByteArray());
    }
    private String key(long id) { return jdbc.queryForObject("SELECT object_key FROM media_asset WHERE id=?", String.class, id); }
    private String state(long id) { return jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", String.class, id); }
    private Long currentCover() { return jdbc.queryForObject("SELECT cover_asset_id FROM equipment WHERE id=?", Long.class, equipmentId); }
    private int countAssets() { return jdbc.queryForObject("SELECT COUNT(*) FROM media_asset WHERE uploaded_by=?", Integer.class, ADMIN); }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableTransactionManagement
    @MapperScan(basePackageClasses = {EquipmentMapper.class, WorkoutCatalogLockMapper.class, FoodMapper.class, AllergenMapper.class})
    @Import({FoodController.class, FoodCatalogService.class, AdminMediaController.class, MediaAssetService.class, ImageUploadValidator.class, AdminStore.class,
            TrainingCatalogController.class, TrainingCatalogService.class, AdminCatalogService.class, WorkoutCatalogLockService.class,
            GlobalExceptionHandler.class, SecurityConfig.class, AccountAccess.class, RestAuthenticationEntryPoint.class, RestAccessDeniedHandler.class})
    static class Config {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean DataSourceTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source) { return new JdbcTemplate(source); }
        @Bean NamedParameterJdbcTemplate namedParameterJdbcTemplate(JdbcTemplate jdbc) { return new NamedParameterJdbcTemplate(jdbc); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
        @Bean ObjectStorage storage() { return mock(ObjectStorage.class); }
        @Bean MinioStorageProperties properties() { var properties = new MinioStorageProperties(); properties.setEnabled(true); return properties; }
        @Bean SqlSessionFactory sqlSessionFactory(DataSource source, Flyway flyway) throws Exception {
            var configuration = new MybatisConfiguration(); configuration.setMapUnderscoreToCamelCase(true);
            var pagination = new MybatisPlusInterceptor(); pagination.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
            var factory = new MybatisSqlSessionFactoryBean(); factory.setDataSource(source); factory.setConfiguration(configuration);
            factory.setPlugins(pagination); return factory.getObject();
        }
        @Bean static MethodValidationPostProcessor methodValidationPostProcessor() { return new MethodValidationPostProcessor(); }
        @Bean JwtDecoder jwtDecoder() {
            return token -> Jwt.withTokenValue(token).header("alg", "RS256").subject(Long.toString(token.equals("admin") ? ADMIN : MEMBER))
                    .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(3600)).claim("roles", List.of(token.equals("admin") ? "ADMIN" : "MEMBER")).build();
        }
    }
}
