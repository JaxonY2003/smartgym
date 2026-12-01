-- V36: 扩充按组数/次数编排的徒手候选。只新增缺失条目，不修改、批准或重新启用已有同名动作。
-- 本迁移只处理本次实际插入的 ID；不会把通用目录全量设为可编排，也不引入按秒计时动作。
SET NAMES utf8mb4;
CREATE TEMPORARY TABLE smartgym_v36_new_exercise (id BIGINT UNSIGNED PRIMARY KEY);
START TRANSACTION;
SET @smartgym_bodyweight_id = (SELECT MIN(id) FROM equipment
    WHERE name='徒手' AND category='BODYWEIGHT' AND status='ACTIVE');


INSERT INTO exercise(name,english_name,description,difficulty,default_rest_seconds,instructions,
                     contraindications_json,status,agent_plan_eligible)
SELECT '徒手深蹲','Bodyweight Squat','无需外部负重的下肢蹲起动作。','BEGINNER',60,'双脚稳定站立，屈髋屈膝下蹲至舒适范围，再用双脚蹬地站起；膝盖与脚尖方向保持一致。',
       '["膝关节急性疼痛", "髋部急性疼痛"]','ACTIVE',0
WHERE NOT EXISTS(SELECT 1 FROM exercise WHERE name='徒手深蹲')
  AND @smartgym_bodyweight_id IS NOT NULL
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='QUADRICEPS' AND status='ACTIVE')
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='GLUTES' AND status='ACTIVE')
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='CORE' AND status='ACTIVE');
SET @smartgym_new_exercise_id = IF(ROW_COUNT()=1,LAST_INSERT_ID(),NULL);
INSERT INTO smartgym_v36_new_exercise(id) SELECT @smartgym_new_exercise_id WHERE @smartgym_new_exercise_id IS NOT NULL;
INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity)
SELECT @smartgym_new_exercise_id,@smartgym_bodyweight_id,1,NULL WHERE @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='QUADRICEPS' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='GLUTES' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'SECONDARY' FROM muscle_group
WHERE code='CORE' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise(name,english_name,description,difficulty,default_rest_seconds,instructions,
                     contraindications_json,status,agent_plan_eligible)
SELECT '反向弓步蹲','Reverse Lunge','交替向后迈步完成的自重下肢动作；次数按双侧合计。','BEGINNER',60,'站稳后向后迈一步，两膝屈曲至舒适范围，再回到站姿并换侧；保持躯干稳定。',
       '["膝关节急性疼痛", "髋部急性疼痛", "平衡能力受限"]','ACTIVE',0
WHERE NOT EXISTS(SELECT 1 FROM exercise WHERE name='反向弓步蹲')
  AND @smartgym_bodyweight_id IS NOT NULL
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='QUADRICEPS' AND status='ACTIVE')
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='GLUTES' AND status='ACTIVE');
SET @smartgym_new_exercise_id = IF(ROW_COUNT()=1,LAST_INSERT_ID(),NULL);
INSERT INTO smartgym_v36_new_exercise(id) SELECT @smartgym_new_exercise_id WHERE @smartgym_new_exercise_id IS NOT NULL;
INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity)
SELECT @smartgym_new_exercise_id,@smartgym_bodyweight_id,1,NULL WHERE @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='QUADRICEPS' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='GLUTES' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise(name,english_name,description,difficulty,default_rest_seconds,instructions,
                     contraindications_json,status,agent_plan_eligible)
SELECT '站姿提踵','Standing Calf Raise','双脚站立完成的自重小腿动作。','BEGINNER',45,'双脚与髋同宽站稳，缓慢抬起脚跟，再控制脚跟落回地面；避免弹震。',
       '["踝关节急性疼痛", "跟腱急性损伤", "平衡能力受限"]','ACTIVE',0
WHERE NOT EXISTS(SELECT 1 FROM exercise WHERE name='站姿提踵')
  AND @smartgym_bodyweight_id IS NOT NULL
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='CALVES' AND status='ACTIVE');
SET @smartgym_new_exercise_id = IF(ROW_COUNT()=1,LAST_INSERT_ID(),NULL);
INSERT INTO smartgym_v36_new_exercise(id) SELECT @smartgym_new_exercise_id WHERE @smartgym_new_exercise_id IS NOT NULL;
INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity)
SELECT @smartgym_new_exercise_id,@smartgym_bodyweight_id,1,NULL WHERE @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='CALVES' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise(name,english_name,description,difficulty,default_rest_seconds,instructions,
                     contraindications_json,status,agent_plan_eligible)
SELECT '鸟狗式','Bird Dog','四点支撑下交替伸展对侧手臂与腿的动态核心动作；次数按双侧合计。','BEGINNER',45,'双手双膝撑地，缓慢伸出对侧手臂与腿，再收回并换侧；保持骨盆和腰背稳定。',
       '["腕关节无法承重", "膝关节无法承重", "腰部急性疼痛"]','ACTIVE',0
WHERE NOT EXISTS(SELECT 1 FROM exercise WHERE name='鸟狗式')
  AND @smartgym_bodyweight_id IS NOT NULL
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='CORE' AND status='ACTIVE')
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='BACK' AND status='ACTIVE')
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='GLUTES' AND status='ACTIVE');
SET @smartgym_new_exercise_id = IF(ROW_COUNT()=1,LAST_INSERT_ID(),NULL);
INSERT INTO smartgym_v36_new_exercise(id) SELECT @smartgym_new_exercise_id WHERE @smartgym_new_exercise_id IS NOT NULL;
INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity)
SELECT @smartgym_new_exercise_id,@smartgym_bodyweight_id,1,NULL WHERE @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='CORE' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'SECONDARY' FROM muscle_group
WHERE code='BACK' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'SECONDARY' FROM muscle_group
WHERE code='GLUTES' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise(name,english_name,description,difficulty,default_rest_seconds,instructions,
                     contraindications_json,status,agent_plan_eligible)
SELECT '死虫式','Dead Bug','仰卧交替伸展对侧手臂与腿的动态核心动作；次数按双侧合计。','BEGINNER',45,'仰卧，抬起双臂和屈曲的双腿；缓慢伸展对侧手臂与腿后收回换侧，保持腰背稳定，动作范围以可控制为准。',
       '["腰部急性疼痛", "髋部急性疼痛"]','ACTIVE',0
WHERE NOT EXISTS(SELECT 1 FROM exercise WHERE name='死虫式')
  AND @smartgym_bodyweight_id IS NOT NULL
  AND EXISTS(SELECT 1 FROM muscle_group WHERE code='CORE' AND status='ACTIVE');
SET @smartgym_new_exercise_id = IF(ROW_COUNT()=1,LAST_INSERT_ID(),NULL);
INSERT INTO smartgym_v36_new_exercise(id) SELECT @smartgym_new_exercise_id WHERE @smartgym_new_exercise_id IS NOT NULL;
INSERT INTO exercise_equipment(exercise_id,equipment_id,required,required_quantity)
SELECT @smartgym_new_exercise_id,@smartgym_bodyweight_id,1,NULL WHERE @smartgym_new_exercise_id IS NOT NULL;

INSERT INTO exercise_muscle(exercise_id,muscle_group_id,muscle_role)
SELECT @smartgym_new_exercise_id,id,'PRIMARY' FROM muscle_group
WHERE code='CORE' AND status='ACTIVE' AND @smartgym_new_exercise_id IS NOT NULL;

UPDATE exercise e JOIN smartgym_v36_new_exercise n ON n.id=e.id SET e.agent_plan_eligible=1;
COMMIT;
DROP TEMPORARY TABLE smartgym_v36_new_exercise;
