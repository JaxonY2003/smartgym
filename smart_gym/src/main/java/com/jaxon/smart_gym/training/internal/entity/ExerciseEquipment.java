package com.jaxon.smart_gym.training.internal.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.jaxon.smart_gym.common.entity.BaseEntity;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("exercise_equipment")
public class ExerciseEquipment extends BaseEntity {

    private Long exerciseId;
    private Long equipmentId;
    private Boolean required;
    /** 必需实体器械数量；null 表示尚未维护，不能默认当作 1。 */
    private Integer requiredQuantity;
}
