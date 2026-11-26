package com.jaxon.smart_gym.profile.internal.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.jaxon.smart_gym.common.entity.BaseEntity;

import lombok.Getter;
import lombok.Setter;

@TableName("user_equipment")
@Getter 
@Setter 
public class UserEquipment extends BaseEntity{
    
    private Long userId;

    private Long equipmentId;

    private Integer quantity;

    private Boolean active;

    private String note;
}
