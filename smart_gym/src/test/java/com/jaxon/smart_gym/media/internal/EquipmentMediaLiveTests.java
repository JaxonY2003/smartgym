package com.jaxon.smart_gym.media.internal;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import javax.imageio.ImageIO;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;

import com.jaxon.smart_gym.admin.internal.repository.AdminStore;
import com.jaxon.smart_gym.common.storage.minio.MinioStorageConfiguration;
import com.jaxon.smart_gym.identity.internal.security.AccountAccess;
import tools.jackson.databind.json.JsonMapper;

/** 隔离 MySQL + .env 中的真实 MinIO；只操作本测试的随机对象，结束时删除。 */
@Testcontainers
@EnabledIfEnvironmentVariable(named = "SMARTGYM_MINIO_LIVE_TEST", matches = "true")
@SpringBootTest(classes = EquipmentMediaLiveTests.Config.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EquipmentMediaLiveTests {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
            .withDatabaseName("equipment_media_live").withCommand("--skip-log-bin");
    @Autowired JdbcTemplate jdbc;
    @Autowired MediaAssetService media;

    @ParameterizedTest
    @CsvSource({"EQUIPMENT,equipment,EQUIPMENT_COVER", "EXERCISES,exercise,EXERCISE_COVER", "FOODS,food,FOOD_COVER"})
    void uploadsValidatedImageBindsAndReadsRealObjectThenRemovesAndCleansIt(String kind, String table, String purpose) throws Exception {
        jdbc.update("INSERT IGNORE INTO sys_user(id,account,password_hash,display_name) VALUES (98901,'media_live','unused','器械图片联通测试')");
        jdbc.update("INSERT IGNORE INTO sys_user_role(user_id,role_id) SELECT 98901,id FROM sys_role WHERE code='ADMIN'");
        jdbc.update("INSERT INTO " + table + "(id,name" + (table.equals("equipment") ? ",category" : table.equals("exercise") ? ",difficulty" : "")
                + ") VALUES (98901,'目录图片联通测试'" + (table.equals("equipment") ? ",'FREE_WEIGHT'" : table.equals("exercise") ? ",'BEGINNER'" : "") + ")");
        var target = MediaAssetService.CoverTarget.forCatalog(kind);
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(48, 32, BufferedImage.TYPE_INT_RGB), "png", output);
        var file = new MockMultipartFile("file", "equipment-live.png", "image/png", output.toByteArray());
        Long id = null;
        try {
            var uploaded = media.upload(98901, file, purpose, "equipment-live-test");
            id = uploaded.assetId();
            assertEquals(48, uploaded.width());
            var cover = media.bindCover(98901, target, 98901, id, "equipment-live-test");
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            var response = client.send(HttpRequest.newBuilder(URI.create(cover.coverUrl())).timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertArrayEquals(output.toByteArray(), response.body());
            assertEquals("image/png", response.headers().firstValue("Content-Type").orElse(""));
            assertEquals(id, jdbc.queryForObject("SELECT cover_asset_id FROM " + table + " WHERE id=98901", Long.class));
        } finally {
            media.bindCover(98901, target, 98901, null, "equipment-live-test");
            // 只提前本次测试对象的回收时间，其他文件不受影响。
            if (id != null) {
                jdbc.update("UPDATE media_asset SET created_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR WHERE id=?", id);
                media.cleanupUnused();
                assertEquals("DELETED", jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", String.class, id));
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Import({MinioStorageConfiguration.class, MediaAssetService.class, ImageUploadValidator.class, AdminStore.class, AccountAccess.class})
    static class Config {
        @Bean DataSource dataSource() { return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()); }
        @Bean(initMethod = "migrate") Flyway flyway(DataSource source) { return Flyway.configure().dataSource(source).load(); }
        @Bean DataSourceTransactionManager transactionManager(DataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbcTemplate(DataSource source, Flyway flyway) { return new JdbcTemplate(source); }
        @Bean NamedParameterJdbcTemplate namedParameterJdbcTemplate(JdbcTemplate jdbc) { return new NamedParameterJdbcTemplate(jdbc); }
        @Bean JsonMapper jsonMapper() { return JsonMapper.builder().build(); }
    }
}
