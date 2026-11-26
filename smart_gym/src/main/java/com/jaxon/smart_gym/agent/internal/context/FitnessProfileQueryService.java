package com.jaxon.smart_gym.agent.internal.context;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.EquipmentSnapshot;
import com.jaxon.smart_gym.agent.internal.context.HealthCoachContext.HealthConstraintSnapshot;
import com.jaxon.smart_gym.profile.internal.dto.MemberProfileView;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.entity.BodyMetric;
import com.jaxon.smart_gym.profile.internal.entity.HealthConstraint;
import com.jaxon.smart_gym.profile.internal.mapper.BodyMetricMapper;
import com.jaxon.smart_gym.profile.internal.service.HealthProfileService;
import com.jaxon.smart_gym.profile.internal.service.UserEquipmentService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class FitnessProfileQueryService {

    private final HealthProfileService healthProfileService;

    private final BodyMetricMapper bodyMetricMapper;

    private final UserEquipmentService userEquipmentService;

    @Transactional(readOnly = true, timeout = 3)
    public FitnessProfileSnapshot query(
            Long trustedUserId,
            LocalDate referenceDate) {

        if (trustedUserId == null
                || trustedUserId <= 0
                || referenceDate == null) {

            throw new IllegalStateException(
                    "缺少有效的服务端档案查询上下文");
        }

        /*
         * 复用已有档案服务。
         * getProfile 已经查询基础档案和有效训练目标。
         */
        MemberProfileView profile = healthProfileService.getProfile(trustedUserId);
        BodyMetric latestMetric = findLatestBodyMetric(trustedUserId);

        BigDecimal weightKg = null;
        String weightSource = "UNAVAILABLE";
        LocalDateTime weightMeasuredAtUtc = null;

        /*
         * 优先使用身体指标中的最新有效体重。
         */
        if (latestMetric != null
                && latestMetric.getWeightKg() != null) {

            weightKg = latestMetric.getWeightKg();
            weightSource = "BODY_METRIC";
            weightMeasuredAtUtc = latestMetric.getMeasuredAt();

        } else if (profile != null
                && profile.weightKg() != null) {

            weightKg = profile.weightKg();
            weightSource = "MEMBER_PROFILE";
        }
        /*
         * listHealthConstraints 已经过滤 active，
         * 这里继续按基准日期判断开始、结束日期。
         */
        List<HealthConstraintSnapshot> constraints = healthProfileService
                .listHealthConstraints(trustedUserId)
                .stream()
                .filter(item -> isActiveOn(
                        item,
                        referenceDate))
                .map(this::toSnapshot)
                .toList();

        UserEquipmentResponse equipmentConfiguration = userEquipmentService.getConfiguration(
                trustedUserId);

        List<EquipmentSnapshot> availableEquipment = equipmentConfiguration.items()
                .stream()
                .filter(item -> "ACTIVE".equals(item.catalogStatus()))
                .map(item -> new EquipmentSnapshot(
                        item.equipmentId(),
                        item.equipmentName(),
                        item.quantity()))
                .toList();

        return new FitnessProfileSnapshot(
                referenceDate,
                profile != null,
                profile == null ? null : profile.gender(),
                calculateAge(
                        profile == null ? null : profile.birthDate(),
                        referenceDate),
                profile == null ? null : profile.heightCm(),
                weightKg,
                weightSource,
                weightMeasuredAtUtc,
                profile == null
                        ? null
                        : profile.trainingExperience(),
                profile == null
                        ? null
                        : profile.weeklyTrainingDays(),
                profile == null
                        ? null
                        : profile.maxSessionMinutes(),
                profile == null ? List.of() : profile.goals(),
                constraints,
                equipmentConfiguration.configured(),
                availableEquipment);

    }

    private BodyMetric findLatestBodyMetric(
            Long userId) {

        return bodyMetricMapper.selectOne(
                new LambdaQueryWrapper<BodyMetric>()
                        .eq(BodyMetric::getUserId, userId)
                        .isNotNull(BodyMetric::getWeightKg)
                        .orderByDesc(BodyMetric::getMeasuredAt)
                        .orderByDesc(BodyMetric::getId)
                        .last("LIMIT 1"));
    }

    private Integer calculateAge(
            LocalDate birthDate,
            LocalDate referenceDate) {

        if (birthDate == null
                || birthDate.isAfter(referenceDate)) {

            return null;
        }

        return Period.between(
                birthDate,
                referenceDate)
                .getYears();
    }

    private boolean isActiveOn(
            HealthConstraint item,
            LocalDate referenceDate) {

        boolean alreadyStarted = item.getStartedOn() == null
                || !item.getStartedOn()
                        .isAfter(referenceDate);

        boolean notEnded = item.getEndedOn() == null
                || !item.getEndedOn()
                        .isBefore(referenceDate);

        return alreadyStarted && notEnded;
    }

    private HealthConstraintSnapshot toSnapshot(
            HealthConstraint item) {

        return new HealthConstraintSnapshot(
                item.getConstraintType(),
                item.getBodyPart(),
                item.getSeverity(),
                item.getDescription());
    }

}
