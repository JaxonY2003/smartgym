-- Original Chinese summaries of public references. Version is the local summary version.
-- Leave published_at NULL when the upstream publication date is unspecified.

INSERT INTO knowledge_source (source_name, source_type, source_url, publisher)
SELECT 'ACSM', 'PUBLIC_WEB', 'https://acsm.org/effective-resistance-training-program-infographic/', 'ACSM'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_source WHERE source_url = 'https://acsm.org/effective-resistance-training-program-infographic/');

INSERT INTO knowledge_document (source_id, title, document_type, content, content_hash, source_url, version, status, published_at)
SELECT MIN(id), '力量训练的渐进超负荷', 'TRAINING',
       '渐进超负荷是随着适应逐步提高阻力训练的挑战。可以调整负重、重复次数或训练量。加重量只是其中一种做法，增加训练难度时应保留对动作和训练量的控制。应以适合自己的起点开始，并逐步调整。',
       SHA2('渐进超负荷是随着适应逐步提高阻力训练的挑战。可以调整负重、重复次数或训练量。加重量只是其中一种做法，增加训练难度时应保留对动作和训练量的控制。应以适合自己的起点开始，并逐步调整。', 256), 'https://acsm.org/effective-resistance-training-program-infographic/', 'v1', 'PUBLISHED', '2026-03-17'
FROM knowledge_source WHERE source_url = 'https://acsm.org/effective-resistance-training-program-infographic/'
ON DUPLICATE KEY UPDATE id = knowledge_document.id;

INSERT INTO knowledge_source (source_name, source_type, source_url, publisher)
SELECT 'American Heart Association', 'PUBLIC_WEB', 'https://www.heart.org/en/healthy-living/exercise-and-physical-activity/fitness-basics/warm-up-cool-down', 'American Heart Association'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_source WHERE source_url = 'https://www.heart.org/en/healthy-living/exercise-and-physical-activity/fitness-basics/warm-up-cool-down');

INSERT INTO knowledge_document (source_id, title, document_type, content, content_hash, source_url, version, status, published_at)
SELECT MIN(id), '运动前热身和运动后放松', 'TRAINING',
       '训练热身应让身体逐渐进入运动状态，可以先以较慢速度进行与正式训练类似的活动。典型的一般运动热身可以持续约五至十分钟。结束运动时可逐步降低速度，以较轻松的活动过渡到休息。',
       SHA2('训练热身应让身体逐渐进入运动状态，可以先以较慢速度进行与正式训练类似的活动。典型的一般运动热身可以持续约五至十分钟。结束运动时可逐步降低速度，以较轻松的活动过渡到休息。', 256), 'https://www.heart.org/en/healthy-living/exercise-and-physical-activity/fitness-basics/warm-up-cool-down', 'v1', 'PUBLISHED', NULL
FROM knowledge_source WHERE source_url = 'https://www.heart.org/en/healthy-living/exercise-and-physical-activity/fitness-basics/warm-up-cool-down'
ON DUPLICATE KEY UPDATE id = knowledge_document.id;

INSERT INTO knowledge_source (source_name, source_type, source_url, publisher)
SELECT 'Mayo Clinic', 'PUBLIC_WEB', 'https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/exercise/art-20045506', 'Mayo Clinic'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_source WHERE source_url = 'https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/exercise/art-20045506');

INSERT INTO knowledge_document (source_id, title, document_type, content, content_hash, source_url, version, status, published_at)
SELECT MIN(id), '训练前饮食与用餐时间', 'NUTRITION',
       '训练前饮食应考虑用餐量、离运动开始还有多久和自己的消化感受。大餐可以放在运动前三到四小时，小餐或点心可以根据耐受放在运动前一到三小时。若离开练很近，少量、容易消化的食物比大餐更便于尝试。',
       SHA2('训练前饮食应考虑用餐量、离运动开始还有多久和自己的消化感受。大餐可以放在运动前三到四小时，小餐或点心可以根据耐受放在运动前一到三小时。若离开练很近，少量、容易消化的食物比大餐更便于尝试。', 256), 'https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/exercise/art-20045506', 'v1', 'PUBLISHED', '2023-12-21'
FROM knowledge_source WHERE source_url = 'https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/exercise/art-20045506'
ON DUPLICATE KEY UPDATE id = knowledge_document.id;

INSERT INTO knowledge_source (source_name, source_type, source_url, publisher)
SELECT 'CDC', 'PUBLIC_WEB', 'https://www.cdc.gov/physical-activity-basics/measuring/index.html', 'CDC'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_source WHERE source_url = 'https://www.cdc.gov/physical-activity-basics/measuring/index.html');

INSERT INTO knowledge_document (source_id, title, document_type, content, content_hash, source_url, version, status, published_at)
SELECT MIN(id), '用说话测试判断有氧运动强度', 'TRAINING',
       '说话测试可以用来判断有氧运动强度。中等强度的活动一般可以说话，但唱歌会较困难；较高强度时，常常说几句话就要停下来换气。这是用呼吸感受粗略估计强度的方法。',
       SHA2('说话测试可以用来判断有氧运动强度。中等强度的活动一般可以说话，但唱歌会较困难；较高强度时，常常说几句话就要停下来换气。这是用呼吸感受粗略估计强度的方法。', 256), 'https://www.cdc.gov/physical-activity-basics/measuring/index.html', 'v1', 'PUBLISHED', '2025-12-04'
FROM knowledge_source WHERE source_url = 'https://www.cdc.gov/physical-activity-basics/measuring/index.html'
ON DUPLICATE KEY UPDATE id = knowledge_document.id;

INSERT INTO knowledge_source (source_name, source_type, source_url, publisher)
SELECT 'CDC', 'PUBLIC_WEB', 'https://www.cdc.gov/physical-activity-basics/guidelines/adults.html', 'CDC'
WHERE NOT EXISTS (SELECT 1 FROM knowledge_source WHERE source_url = 'https://www.cdc.gov/physical-activity-basics/guidelines/adults.html');

INSERT INTO knowledge_document (source_id, title, document_type, content, content_hash, source_url, version, status, published_at)
SELECT MIN(id), '成年人的运动频率与力量训练建议', 'TRAINING',
       '成年人运动频率可以参考每周不少于一百五十分钟的中等强度有氧活动，以及每周至少两天的肌肉力量训练。力量训练应覆盖主要肌群。有氧活动可以分散安排在一周内。',
       SHA2('成年人运动频率可以参考每周不少于一百五十分钟的中等强度有氧活动，以及每周至少两天的肌肉力量训练。力量训练应覆盖主要肌群。有氧活动可以分散安排在一周内。', 256), 'https://www.cdc.gov/physical-activity-basics/guidelines/adults.html', 'v1', 'PUBLISHED', '2023-12-20'
FROM knowledge_source WHERE source_url = 'https://www.cdc.gov/physical-activity-basics/guidelines/adults.html'
ON DUPLICATE KEY UPDATE id = knowledge_document.id;

INSERT INTO knowledge_chunk (document_id, chunk_no, content, content_hash, status)
SELECT id, 0, content, content_hash, 'INDEXED'
FROM knowledge_document
WHERE version = 'v1' AND source_url IN (
    'https://acsm.org/effective-resistance-training-program-infographic/',
    'https://www.heart.org/en/healthy-living/exercise-and-physical-activity/fitness-basics/warm-up-cool-down',
    'https://www.mayoclinic.org/healthy-lifestyle/fitness/in-depth/exercise/art-20045506',
    'https://www.cdc.gov/physical-activity-basics/measuring/index.html',
    'https://www.cdc.gov/physical-activity-basics/guidelines/adults.html')
AND (title, content_hash) IN (
    ('力量训练的渐进超负荷', SHA2('渐进超负荷是随着适应逐步提高阻力训练的挑战。可以调整负重、重复次数或训练量。加重量只是其中一种做法，增加训练难度时应保留对动作和训练量的控制。应以适合自己的起点开始，并逐步调整。', 256)),
    ('运动前热身和运动后放松', SHA2('训练热身应让身体逐渐进入运动状态，可以先以较慢速度进行与正式训练类似的活动。典型的一般运动热身可以持续约五至十分钟。结束运动时可逐步降低速度，以较轻松的活动过渡到休息。', 256)),
    ('训练前饮食与用餐时间', SHA2('训练前饮食应考虑用餐量、离运动开始还有多久和自己的消化感受。大餐可以放在运动前三到四小时，小餐或点心可以根据耐受放在运动前一到三小时。若离开练很近，少量、容易消化的食物比大餐更便于尝试。', 256)),
    ('用说话测试判断有氧运动强度', SHA2('说话测试可以用来判断有氧运动强度。中等强度的活动一般可以说话，但唱歌会较困难；较高强度时，常常说几句话就要停下来换气。这是用呼吸感受粗略估计强度的方法。', 256)),
    ('成年人的运动频率与力量训练建议', SHA2('成年人运动频率可以参考每周不少于一百五十分钟的中等强度有氧活动，以及每周至少两天的肌肉力量训练。力量训练应覆盖主要肌群。有氧活动可以分散安排在一周内。', 256)))
ON DUPLICATE KEY UPDATE id = knowledge_chunk.id;
