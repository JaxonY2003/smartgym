package com.jaxon.smart_gym.profile.internal.service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.jaxon.smart_gym.common.exception.BusinessException;
import com.jaxon.smart_gym.profile.internal.dto.request.ReplaceUserEquipmentRequest;
import com.jaxon.smart_gym.profile.internal.dto.response.UserEquipmentResponse;
import com.jaxon.smart_gym.profile.internal.entity.UserEquipment;
import com.jaxon.smart_gym.profile.internal.mapper.UserEquipmentMapper;
import com.jaxon.smart_gym.training.internal.entity.Equipment;
import com.jaxon.smart_gym.training.internal.mapper.EquipmentMapper;

@Service
public class UserEquipmentService {

    private static final String ACTIVE = "ACTIVE";

    private final UserEquipmentMapper userEquipmentMapper;
    private final EquipmentMapper equipmentMapper;

    public UserEquipmentService(
            UserEquipmentMapper userEquipmentMapper,
            EquipmentMapper equipmentMapper) {
        this.userEquipmentMapper = userEquipmentMapper;
        this.equipmentMapper = equipmentMapper;
    }

    /**
     * 整体替换用户可使用的器械；空数组表示已配置为没有器械。
     */
    @Transactional
    public UserEquipmentResponse replaceConfiguration(
            Long userId,
            ReplaceUserEquipmentRequest request) {
        requireUserId(userId);
        Map<Long, Integer> quantities = validateRequest(request);

        if (userEquipmentMapper.lockOwnerForEquipmentChange(userId) == null) {
            throw invalidUser();
        }

        // Validate every item before deleting any existing configuration.
        Map<Long, Equipment> catalog = loadEquipmentCatalog(quantities.keySet());
        for (Long equipmentId : quantities.keySet()) {
            Equipment equipment = catalog.get(equipmentId);
            if (equipment == null) {
                throw new BusinessException(
                        "EQUIPMENT_NOT_FOUND", "器械不存在：" + equipmentId, HttpStatus.NOT_FOUND);
            }
            if (!ACTIVE.equals(equipment.getStatus())) {
                throw new BusinessException(
                        "EQUIPMENT_UNAVAILABLE", "器械已停用：" + equipment.getName(), HttpStatus.CONFLICT);
            }
        }

        userEquipmentMapper.delete(
                new LambdaQueryWrapper<UserEquipment>()
                        .eq(UserEquipment::getUserId, userId));

        for (Map.Entry<Long, Integer> entry : quantities.entrySet()) {
            UserEquipment item = new UserEquipment();
            item.setUserId(userId);
            item.setEquipmentId(entry.getKey());
            item.setQuantity(entry.getValue());
            item.setActive(true);
            userEquipmentMapper.insert(item);
        }

        userEquipmentMapper.markConfigured(userId);
        return getConfiguration(userId);
    }

    /**
     * 返回保存的配置，包括后来被公共目录停用的器械。
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public UserEquipmentResponse getConfiguration(Long userId) {
        requireUserId(userId);
        boolean configured = userEquipmentMapper.countConfiguration(userId) > 0;
        List<UserEquipment> relations = userEquipmentMapper.selectList(
                new LambdaQueryWrapper<UserEquipment>()
                        .eq(UserEquipment::getUserId, userId)
                        .eq(UserEquipment::getActive, true)
                        .gt(UserEquipment::getQuantity, 0)
                        .orderByAsc(UserEquipment::getEquipmentId));

        if (relations.isEmpty()) {
            return new UserEquipmentResponse(configured, List.of());
        }

        Map<Long, Equipment> catalog = loadEquipmentCatalog(relations.stream()
                .map(UserEquipment::getEquipmentId)
                .toList());
        List<UserEquipmentResponse.EquipmentItem> items = relations.stream()
                .map(relation -> toResponseItem(relation, catalog))
                .toList();
        return new UserEquipmentResponse(configured, items);
    }

    private Map<Long, Integer> validateRequest(ReplaceUserEquipmentRequest request) {
        if (request == null || request.items() == null) {
            throw validationError("器械列表不能为空，清空配置请传空数组");
        }

        Map<Long, Integer> quantities = new LinkedHashMap<>();
        for (ReplaceUserEquipmentRequest.EquipmentItem item : request.items()) {
            if (item == null) {
                throw validationError("器械项不能为空");
            }
            if (item.equipmentId() == null || item.equipmentId() <= 0) {
                throw validationError("器械 ID 必须大于 0");
            }
            if (item.quantity() == null || item.quantity() <= 0) {
                throw validationError("器械数量必须大于 0");
            }
            if (quantities.putIfAbsent(item.equipmentId(), item.quantity()) != null) {
                throw validationError("同一种器械不能重复提交：" + item.equipmentId());
            }
        }
        return quantities;
    }

    private Map<Long, Equipment> loadEquipmentCatalog(Collection<Long> equipmentIds) {
        if (equipmentIds.isEmpty()) {
            return Map.of();
        }
        return equipmentMapper.selectList(
                new LambdaQueryWrapper<Equipment>()
                        .in(Equipment::getId, equipmentIds))
                .stream()
                .collect(Collectors.toMap(Equipment::getId, Function.identity()));
    }

    private UserEquipmentResponse.EquipmentItem toResponseItem(
            UserEquipment relation,
            Map<Long, Equipment> catalog) {
        Equipment equipment = catalog.get(relation.getEquipmentId());
        if (equipment == null) {
            throw new BusinessException(
                    "EQUIPMENT_DATA_INVALID", "用户器械配置关联的数据不存在", HttpStatus.INTERNAL_SERVER_ERROR);
        }
        return new UserEquipmentResponse.EquipmentItem(
                equipment.getId(), equipment.getName(), relation.getQuantity(), equipment.getStatus());
    }

    private void requireUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw invalidUser();
        }
    }

    private BusinessException invalidUser() {
        return new BusinessException("AUTH_TOKEN_INVALID", "登录状态无效，请重新登录", HttpStatus.UNAUTHORIZED);
    }

    private BusinessException validationError(String message) {
        return new BusinessException("VALIDATION_ERROR", message, HttpStatus.UNPROCESSABLE_ENTITY);
    }
}
