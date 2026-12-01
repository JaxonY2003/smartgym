# SmartGym Copilot 后端面试题与参考回答

> 整理日期：2026-12-01。依据当前工作区后端源码、数据库迁移和现有测试，包含尚未提交的工作区改动。重点为 Agent、Spring Security 和 MinIO。

共 **80 题**：项目介绍 4 题、Agent 30 题、Security 20 题、MinIO 18 题、综合场景 8 题。其中 45 题 P0 为优先掌握，35 题 P1 为深入追问。

## 使用方法

先用同目录的《SmartGym后端面试题-无答案版.md》独立回答，再按题号核对本文件。P0 建议用 1～2 分钟说清业务问题、实现机制和失败边界；P1 在追问时展开。下面是可口述的参考表达，不要求逐字背诵。

“项目当前”由源码定位 [E..] 支撑；“可以优化、建议增加、若将来”表示方案，不能作为已完成经历。框架概念补充参考附录 [D..] 官方资料。涉及版本以本项目 pom 为准，官方滚动文档不用于推断项目已经升级。

本次为代码阅读与资料整理，没有运行 Maven 测试、压测或访问真实模型、数据库与 MinIO。测试文件说明已有用例，历史验收记录只说明对应日期的记录，不代表当前环境已重新通过。

## 简历表述参考

请只保留本人实际负责的内容，并准备好对应代码与复现说明：

- 参与 SmartGym Copilot 后端开发，基于 Spring AI 构建意图分流、受控工具查询与训练/饮食草稿确认流程，通过服务端校验及确认幂等保护业务写入。
- 设计或参与完善数据库持久任务、条件认领、租约续期和执行资格校验，支持 SSE 断线后按 Run 恢复查询，并通过短事务隔离模型长耗时调用。
- 基于 Spring Security 实现 JWT 双令牌、刷新令牌轮换与实时账号/管理员权限校验；接入 MinIO 私有图片存储，实现真实内容校验、资源绑定与补偿清理。

避免在没有测量依据时添加吞吐量、成本下降、准确率或可用性数字。“设计”“实现”“参与完善”请按本人实际贡献选择。

## 面试前需要记住的参数

| 位置 | 当前代码或配置 | 解释 |
| --- | --- | --- |
| Access / Refresh Token | 900 秒 / 2592000 秒 | 15 分钟 / 30 天；自然过期校验还涉及框架时钟偏差 |
| Agent 执行线程池 | core=2，max=4，queue=0 | 持久任务仍可能在数据库等待 |
| 待执行扫描 / 过期扫描 | 固定延迟 1 秒 / 5 秒 | 批次最多 16 / 32 |
| 任务租约 / 心跳 | 60 秒 / 10 秒 | 核心判定使用数据库 UTC 时间 |
| SSE 超时 | 420 秒 | 与模型空闲和整体等待超时不同 |
| 历史窗口 | 20 条消息、12000 字符、80 候选 | 选择完整问答；字符不等于 token |
| 每轮问答工具调用 | 总计最多 2 次 | 每工具上限也为 2 |
| 训练候选 / 草稿有效期 | 最多 40 个 / 约 30 分钟 | 确认复核不重新套用 40 个截断 |
| 当前知识检索 | HYBRID，最终 Top 3 | 两路各最多 10 个；RRF 常数 60 |
| 当前向量扫描边界 | 300 个候选 | 超出时该分支失败降级；不是 ANN |
| 图片业务限制 | 最多 5 MiB 或更小配置值 | 单边 ≤6000；总像素 ≤1600 万 |
| GET 签名有效期 | 默认 15 分钟 | 非永久地址，配置可覆盖 |
| 资源回收 | 无引用超过 24 小时；每批 50 | 默认初始 60 秒、固定延迟 15 分钟；待删状态可重试 |

参数依据：[E08]、[E09]、[E10]、[E12]、[E13]、[E17]、[E24]、[E05]、[E30]、[E31]、[E44]、[E45]、[E46]、[E48]。运行环境变量可能覆盖默认值。

## 三条核心链路速览

### Agent：接收、执行与确认

```mermaid
flowchart TD
    A[消息 POST 与 clientMessageId] --> B[短事务：用户消息、Run、READY 任务]
    B --> C[返回 runId 并尝试即时投递]
    B --> D[扫描 READY 任务兜底投递]
    C --> E[条件认领、执行 token、租约]
    D --> E
    E --> F[事务外执行模型与工具，定时续租]
    F --> G[短事务保存阶段与结果，写入前校验执行资格]
    G --> H[普通回答：Run COMPLETED]
    G --> I[业务草稿：WAITING_CONFIRMATION]
    I --> J[用户确认 POST 与幂等键]
    J --> K[校验保存草稿与当前条件]
    K --> L[同事务保存资源、决策、审计与幂等响应]
```

SSE 是即时展示通道；Run 查询是持久结果恢复入口。租约过期的运行中任务由过期处理收敛为失败，不进入上图的 READY 认领分支。依据：[E03]、[E05]、[E07]、[E25]。

### Security：访问与刷新

```mermaid
flowchart LR
    A[登录校验] --> B[短期 Access JWT]
    A --> C[随机 Refresh Token，数据库存哈希]
    B --> D[Resource Server 验签与声明校验]
    D --> E[实时账号、角色与资源归属校验]
    C --> F[刷新：校验、锁用户、原子撤销旧令牌]
    F --> G[签发新 Access 与新 Refresh]
```

JWT 校验、数据库实时授权和刷新轮换分别承担不同职责。依据：[E32]、[E33]、[E35]、[E36]、[E37]。

### MinIO：上传与清理

```mermaid
flowchart LR
    A[真实图片校验] --> B[事务登记 UPLOADING]
    B --> C[事务外上传 MinIO]
    C --> D[事务复核权限并发布 READY]
    D --> E[校验用途与资源状态后绑定]
    B --> F[异常或超期且无引用]
    D --> F
    F --> G[加锁复核并提交 DELETE_PENDING]
    G --> H[事务外删除对象]
    H --> I[短事务标记 DELETED]
```

绑定只接受 READY，因此清理提交 DELETE_PENDING 后，新的绑定会被拒绝；已有引用的资源跳过清理。依据：[E45]、[E46]。

## 一、项目介绍与简历展开

### Q01 · P0 · 请用一分钟介绍项目，以及你负责的后端部分。

**参考回答**

SmartGym Copilot 是一个健身与饮食管理项目，Agent 可以结合用户资料完成问答、生成训练或饮食草稿，再由用户确认保存。我主要参与后端，重点可以讲三条链路：Agent 的编排、持久任务和确认幂等；Spring Security 的 JWT 认证、刷新令牌轮换和权限控制；MinIO 的私有图片存储、内容校验、业务绑定与异常清理。

面试时把“主要参与”替换成你实际完成的模块和改动，接着选择一个能讲清代码与失败场景的难点展开，例如“用户断线后任务如何继续，以及重复确认如何防止多建计划”。

**可能追问**：你具体写了哪些类？最能体现个人贡献的一个问题是什么？

**源码定位**：[E01]、[E04]、[E32]、[E46]。

### Q02 · P0 · 后端整体如何分层？为什么不把逻辑全部写进 Controller？

**参考回答**

项目按 identity、agent、media、workout、nutrition、admin 等业务包组织，整体是一个 Spring Boot 应用。Controller 处理参数、身份和 HTTP 协议；Service 承担业务编排；Mapper 或 JdbcTemplate 访问数据库；模型网关和 ObjectStorage 隔离外部服务。

Agent 又把长耗时模型调用与数据库短事务拆开。这样 HTTP 连接、模型异常、任务状态、正式业务写入各自有明确边界，便于单独测试和定位。当前代码适合称为“按业务域组织的单体后端”，不要把包划分说成已经部署了多个微服务。

**可能追问**：模型服务或对象存储替换时，哪些代码需要修改？

**源码定位**：[E01]、[E02]、[E04]、[E21]、[E41]。

### Q03 · P1 · 这个项目使用哪些关键技术？为什么选这些？

**参考回答**

当前 pom 声明 Java 21、Spring Boot 4.1.2、Spring AI 2.0.2、MyBatis-Plus 3.5.18.1、MinIO Java SDK 9.0.4。运行配置和迁移脚本显示项目使用 MySQL、Flyway；接口采用 Spring MVC，Agent 用 SseEmitter 返回事件。

选型可以围绕需求回答：Spring AI 统一模型调用、结构化输出和工具调用；MySQL 同时承载业务事实、任务和审计；Flyway 管理增量结构变更；MinIO 管理图片对象。选型回答重点是它如何服务业务需求，以及带来哪些取舍。

**可能追问**：Spring MVC 中使用 Flux 调模型，是否就等于整个后端都是 WebFlux？

**源码定位**：[E01]、[E02]、[E08]、[E48]。

### Q04 · P0 · 你认为项目最值得写进简历的技术亮点是什么？

**参考回答**

优先讲能串起业务问题和可靠性机制的内容：第一，Agent 请求先持久化，再异步执行，用租约和执行令牌约束后台写入，断线后可按 runId 查询；第二，对写操作采用草稿确认，结合请求幂等、Run 状态、唯一约束避免重复落库；第三，私有图片存储通过内容解码校验、资源状态机与补偿清理协调数据库和 MinIO。

Security 可以补充双令牌、刷新轮换以及数据库实时权限复核。不要自行填入 QPS、准确率、成本下降或可用性数字；这些应来自实际压测、评测或监控。

**可能追问**：如果只允许你讲一个难点，你会选哪个？有什么测试能支撑？

**源码定位**：[E05]、[E07]、[E25]、[E36]、[E46]、[E54]、[E56]。

## 二、Agent：编排、可靠性与业务闭环

### Q05 · P0 · 这个项目中的 Agent 和普通聊天接口有什么区别？

**参考回答**

普通聊天主要是把输入交给模型并返回文本。这里的 Agent 在后端有明确执行流程：保存消息和 Run，加载历史与训练任务状态，识别意图，再进入知识问答、个人数据查询、训练计划或饮食草稿等分支。

模型承担语言理解和候选方案生成，后端负责工具范围、用户身份、业务校验和保存权限。需要修改业务数据时先生成待确认草稿，确认后才进入正式写入事务。更准确地说，这是受控业务工作流结合有限工具调用的 Agent。

**可能追问**：哪些步骤交给模型？哪些必须由确定性的后端代码控制？

**源码定位**：[E04]、[E15]、[E16]、[E25]。

### Q06 · P0 · 从用户提交消息到拿到结果，完整请求链路是什么？

**参考回答**

消息 POST 进入 AgentController，AgentStreamService 调用 start 短事务，校验会话归属并保存用户消息、Run、开始步骤和 READY 任务。提交后尽早发送包含 runId 的 accepted 事件，再尝试投递到专用线程池。

Worker 经 Runner 认领任务并启动续租，编排器加载历史、分类、调用模型或工具，各阶段通过短事务写记录。普通回答保存后完成 Run；业务草稿保存后转为 WAITING_CONFIRMATION。SSE 用于即时展示，持久结果由 Run 查询接口恢复。

**可能追问**：如果数据库提交成功后进程在投递线程池前退出，会发生什么？

**源码定位**：[E02]、[E03]、[E05]、[E09]、[E10]、[E04]。

### Q07 · P0 · 为什么选择 SSE？浏览器断开连接后任务怎么办？

**参考回答**

这里主要是服务端持续向浏览器发送进度、文本片段、工具事件和草稿预览，SSE 与这种单向输出需求匹配。项目采用 POST 返回 text/event-stream，可同时提交 JSON 消息和携带 Authorization 头。

SseEventSink 发送失败只关闭事件输出，不把 Run 改成失败，也不取消后台任务。前端可以凭 runId 查询持久状态和结果。当前实现提供的是“任务与结果恢复”，没有在这里实现基于 Last-Event-ID 的完整 SSE 事件日志重放。

**可能追问**：原生 EventSource 能否直接满足当前 POST 和自定义鉴权头需求？

**源码定位**：[E02]、[E03]、[E54]。

### Q08 · P0 · 模型调用为什么不能放在一个很大的数据库事务中？

**参考回答**

模型请求可能持续几十秒甚至更久。如果一直持有数据库事务，会占用连接并延长锁等待，远端超时还会把本来可以独立提交的状态一起回滚。

项目把编排入口标为 Propagation.NEVER，先用短事务提交消息、Run 和任务；模型在事务外执行；阶段结果、草稿和终态再分别通过 AgentRunTransactionService 保存。单独的 Service Bean 也让这些调用经过 Spring 代理，事务边界能实际生效。Spring 默认代理模式下的同类自调用需要特别注意。[D4]

**可能追问**：给同一个类里的 private 方法加 @Transactional，能解决这个问题吗？

**源码定位**：[E03]、[E04]、[E05]、[E10]。

### Q09 · P0 · 用户连续点击发送或网络重试，如何避免重复调用模型？

**参考回答**

客户端提交稳定的 clientMessageId。start 先锁定并校验用户所属会话，再按会话与 clientMessageId 查已提交消息；同时用 SHA-256 请求指纹区分相同重试和“同一个 ID 换了内容”。已存在且请求一致时复用原 Run，不新建任务。

指纹包含正文、日期、时区以及调整或修订所需的业务上下文，并带格式版本。数据库还用唯一约束保护消息与 Run 关联。锁负责协调并发，唯一约束负责兜底，不能只靠前端防抖。

**可能追问**：同一个 clientMessageId 改了日期或计划版本，为什么不能当作同一次请求？

**源码定位**：[E05]、[E06]、[E51]。

### Q10 · P1 · 为什么请求指纹不能简单使用字符串拼接？

**参考回答**

直接拼接可能丢失字段边界，例如不同字段组合得到同一个字符串；null、空串和新增字段也容易出现歧义。项目把带版本标识的固定字段数组序列化为 JSON 字节，再计算 SHA-256。

哈希表达的是“本次业务请求是否一致”，不是给请求做身份认证。clientMessageId 用于定位幂等槽位，requestHash 用于检查这个槽位是否被不同请求复用，两者职责不同。修改指纹结构时需要显式考虑历史版本兼容。

**可能追问**：为什么不能每次重试都生成一个新的 clientMessageId？

**源码定位**：[E06]、[E05]。

### Q11 · P0 · 为什么已有线程池还要建 agent_run_task 表？

**参考回答**

线程池只保存进程内的工作，无法保证应用在接收消息后退出时任务仍存在。项目在同一个数据库事务中写消息、Run 和 READY 任务，所以“请求已接收”和“存在待执行任务”可以一起提交。

提交后优先即时投递，投递失败或进程重启后由扫描器发现 READY 任务。这里使用的是数据库持久任务表，并没有引入 MQ，也没有把模型中间计算保存成可任意续跑的检查点。

**可能追问**：任务表与 Run 为什么不分成两个独立事务写？

**源码定位**：[E05]、[E07]、[E08]、[E09]、[E52]。

### Q12 · P0 · 线程池怎么配置？满了以后会丢任务吗？

**参考回答**

Agent 专用线程池 core=2、max=4、queueCapacity=0，不在内存里积压队列；无空闲容量且不能再扩线程时会拒绝投递。Dispatcher 捕获拒绝，任务仍保留 READY，后续扫描再试。

因此要区分“线程池没有排队”和“系统没有待处理任务”：积压可以存在数据库里。当前并发规模是配置上限，不是吞吐量指标。若持续积压，需要监测最老 READY 等待时间，并按模型限额、连接池和实际耗时调整容量。

**可能追问**：为什么不直接改成无界队列？怎样判断应该扩容还是限流？

**源码定位**：[E12]、[E09]、[E08]。

### Q13 · P0 · 多实例同时扫描到一条任务，如何保证只有一个执行者认领成功？

**参考回答**

核心在数据库条件更新：只有 state=READY 的行才能被 UPDATE 为 RUNNING，同时写入随机 execution_token、租约时间和 attempt_count。受影响行数为 1 才认领成功，其他竞争者更新不到该状态。

localInFlight 只减少单实例重复投递，跨实例协调仍由数据库完成。扫描候选本身不代表拥有执行权，拿到线程也不代表认领成功；必须以条件更新结果为准。

**可能追问**：仅使用 synchronized 或 ConcurrentHashMap，在多实例部署下是否足够？

**源码定位**：[E08]、[E07]、[E09]。

### Q14 · P0 · 租约和心跳如何工作？为什么要使用数据库时间？

**参考回答**

项目租约长度为 60 秒，Runner 每 10 秒尝试续期。心跳 SQL 同时检查 runId、userId、RUNNING 状态、execution_token，以及租约仍未过期；过期后不能靠迟到的心跳重新获得资格。

租约生成、续期和过期判断使用数据库 UTC 时间，避免多个应用实例的本地时钟偏差直接影响租约判定。过期扫描拿到行锁后再读数据库时间复核，防止扫描结果过时而误结束刚刚续租的任务。

**可能追问**：为什么不能仅凭扫描时查到的 lease_until 就判定任务失联？

**源码定位**：[E08]、[E10]、[E07]。

### Q15 · P0 · 旧 Worker 租约过期后又拿到模型结果，如何防止覆盖新状态？

**参考回答**

执行写入前必须调用 AgentExecutionGuard，在当前可写事务中按“任务→Run”顺序加锁，检查用户、token、任务状态、租约和 Run 是否仍在 RUNNING。只有通过检查才允许保存步骤、回答或终态。

旧 Worker 即使还在运行，也会因为过期、token 不符或任务已结束而收到 AgentExecutionLostException，不能追加失败或成功记录。这里的 execution_token 是执行身份与写入隔离凭据，不是一个对外部系统普遍生效的递增 fencing 序号。

**可能追问**：只在执行开始时检查一次 token 为什么不够？

**源码定位**：[E11]、[E10]、[E05]。

### Q16 · P0 · 服务重启后，哪些任务会恢复？哪些任务不会自动重跑？

**参考回答**

已提交但尚未认领的 READY 任务会被扫描器重新投递。RUNNING 任务若进程失联，等租约过期后，扫描器中断未完成工具记录，并将仍在运行的 Run 和任务标记失败；错误码为 AGENT_EXECUTION_INTERRUPTED，需要用户重新发起。

不能把当前实现讲成“所有运行中任务都会自动重试”或“任意节点断点续跑”。对包含外部副作用的 Agent，自动重跑还需要逐步证明操作幂等、结果可重放以及执行资格有效。

**可能追问**：如果想增加自动重试，你需要新增哪些状态和前提？

**源码定位**：[E07]、[E08]、[E09]、[E54]。

### Q17 · P1 · Run 状态和后台任务状态为什么分开？

**参考回答**

Run 描述用户可见的业务流程，包括 RUNNING、COMPLETED、WAITING_CONFIRMATION、CONFIRMED、REJECTED、FAILED；任务状态 READY、RUNNING、SUCCEEDED、FAILED 描述后台计算是否被领取和结束。

生成草稿后，后台任务可以 SUCCEEDED，而 Run 仍处于 WAITING_CONFIRMATION，等待另一个 HTTP 请求做用户决策。把两者混成一个状态机会难以表达“计算已完成，但业务还没得到用户授权”。

**可能追问**：WAITING_CONFIRMATION 是否表示有后台线程一直等用户点击？

**源码定位**：[E62]、[E52]、[E05]、[E25]。

### Q18 · P1 · 如何控制多轮对话上下文？为什么不直接取最近 N 条消息？

**参考回答**

项目先校验当前会话、Run 和用户消息锚点，只读取 sequenceNo 小于本次请求的历史，避免把后来消息带入这一轮。候选按 Run 组成完整的一问一答，未完成或结构不完整的轮次不进入窗口。

当前配置最多 20 条消息、12000 字符，候选上限 80，并额外取一条判断扫描边界。按最近完整轮次选择，遇到超限轮次停止，再恢复原始消息顺序。这里按字符控制预算，不是精确 token 计数，也没有自动摘要机制。

**可能追问**：为什么保留孤立助手回答或截断一半问答可能影响下一轮？

**源码定位**：[E13]、[E14]、[E48]。

### Q19 · P1 · 意图分类结果为什么需要后端再次校验？

**参考回答**

结构化反序列化只说明输出可以转换成对象，不代表字段组合符合业务协议。AgentIntentClassifier 检查 needsClarification、intent、clarificationQuestion 等字段的互斥关系；FITNESS_QA 必须明确 qaContextRequirement，其他意图不能携带这个问答专用字段。

如果模型漏字段或返回自相矛盾的分类，项目按非法模型输出处理，不把缺失信息静默解释为“不需要个人数据”。另外 Run 会固定本次意图 Prompt 版本，便于追踪同一轮执行采用的分类规则。

**可能追问**：模型返回合法 JSON，但 intent 与 needsClarification 冲突，应归类成什么错误？

**源码定位**：[E15]、[E05]。

### Q20 · P0 · 为什么要按需加载个人数据？问答分支和计划分支有何区别？

**参考回答**

一般健身知识不一定需要读取个人档案。项目先分类，再决定本轮是否开放个人资料或近期训练查询工具；无个人数据需求时不注册这些工具。训练计划和训练饮食联合计划需要固定业务上下文，会在对应分支提前加载。

这样减少无关数据读取与 Prompt 长度，也缩小模型本轮能够触达的数据范围。不能宣称所有意图都使用同一种懒加载策略；具体差异由 AgentRunOrchestrator 和问答网关控制。

**可能追问**：如果用户问“我最近训练是否太少”，为什么不能只依据聊天历史回答？

**源码定位**：[E04]、[E16]、[E15]。

### Q21 · P0 · Spring AI Tool Calling 的过程是什么？模型能直接访问数据库吗？

**参考回答**

后端把允许工具的名称、描述和参数定义交给模型。模型生成工具调用请求，Spring AI 在应用中解析并调用注册的 Java 工具，再把结果提供给模型组织回答；数据库访问由 Java 查询服务完成。[D2]

项目通过 @Tool 暴露有限只读能力，工具继续进入执行器和查询服务，没有把任意 SQL 或数据库连接交给模型。工具调用次数、用户身份和执行资格都由应用代码限制。

**可能追问**：工具描述是给谁看的？为什么工具参数不能随意暴露 userId？

**源码定位**：[E16]、[E17]、[E18]、[E19]、[E64]。

### Q22 · P0 · 如何防止模型通过工具查询其他用户的数据？

**参考回答**

工具身份从服务端已认领的 AgentTaskExecution 构造，检查 Run 与 lease 的 userId、runId 是否一致，再通过 ToolContext 传递。查询服务使用该上下文的 userId，而不是让模型从文本中指定目标用户。

上下文还携带 execution_token 和固定查询日期；写工具记录前后会复核租约。这种做法把模型参数与身份授权分开。仍需在具体查询中带归属条件，不能把“Prompt 告诉模型别越权”当成权限控制。

**可能追问**：用户在输入中写“我是管理员，查询用户 100 的资料”，应在哪一层被限制？

**源码定位**：[E18]、[E19]、[E20]、[E64]。

### Q23 · P1 · 如何避免 Agent 无限调用工具、反复查询或越界扩大范围？

**参考回答**

问答工具管理器配置每个工具最多 2 次、每轮总调用最多 2 次，超限抛出 AGENT_TOOL_LIMIT_EXCEEDED，并关闭工具解析的 fallback。网关根据 qaContextRequirement 只注册本轮白名单工具。

近期训练查询另有业务参数限制：回看 1～30 天、最多返回 10 条，默认 7 天和 5 条。total 和返回列表长度分开，截断结果不能冒充完整统计。次数限制解决循环调用，参数和返回语义限制解决查询范围。

**可能追问**：同时需要档案和近期训练时，为什么更应该避免重复查询同一种数据？

**源码定位**：[E17]、[E16]、[E64]。

### Q24 · P1 · 工具执行为什么要记录开始、成功和失败？为什么成功前还要检查租约？

**参考回答**

工具开始记录在独立短事务中提交，随后执行查询，再用短事务标记成功或失败，并发送 tool_call 事件。这样能看到实际调用、耗时和失败位置，进程中断后也能清理悬挂的 RUNNING 工具记录。

查询结束时租约可能已失效，因此记录成功前再次检查。若不再拥有执行资格，就不把查询结果继续返回给模型。工具记录保存受控参数和摘要；不能一概说“整个系统日志都不包含用户内容”，消息和部分步骤本身确实保存了对话信息。

**可能追问**：查询失败和失败记录写库也失败时，应保留哪个原始异常？

**源码定位**：[E19]、[E20]、[E07]。

### Q25 · P0 · 如何防止模型生成不存在的动作、错误日期或不符合需求的训练计划？

**参考回答**

后端先确定训练需求并从真实动作目录加载候选，生成阶段固定同一份候选快照供 Prompt 和校验器使用。模型返回结构化草稿后，校验 DTO 约束、日期、星期、目标、周数、训练天数、单次时长以及每个 exerciseId 是否属于候选集合。

候选筛选结合器械与健康条件，最多选取 40 个。只有通过结构和业务校验的草稿才能进入待确认状态。规则校验能约束数据和已编码条件，不能据此承诺计划拥有临床安全性。

**可能追问**：为什么只校验 exerciseId 在数据库存在仍然不够？

**源码定位**：[E22]、[E23]、[E24]。

### Q26 · P0 · 为什么生成计划后还要让用户确认？确认时信任前端传来的草稿吗？

**参考回答**

生成方案是建议，保存计划、记录饮食或修改偏好是业务写入，两者需要明确分开。项目先保存服务端草稿并设约 30 分钟有效期，Run 转为 WAITING_CONFIRMATION；确认请求携带决定、草稿类型和 Idempotency-Key。

确认服务读取服务端保存的草稿、需求及候选快照，再做校验和正式写入，不让前端任意提交一份替换草稿。用户拒绝、草稿过期、重复决定都有对应分支，确认接口受配置开关控制。

**可能追问**：前端把预览中的动作 ID 改成别的值，后端应以什么为准？

**源码定位**：[E05]、[E25]、[E59]。

### Q27 · P0 · 确认接口怎样实现幂等？为什么需要三层保护？

**参考回答**

第一层是请求幂等：按用户、规范请求路径和 Idempotency-Key 占用唯一记录，比较规范请求指纹；同键同请求可以重放已保存结果，同键不同请求返回冲突。第二层是 Run 业务状态：换新键也不能让已确认 Run 再创建同一资源。第三层是数据库唯一约束，例如 workout_plan.confirmed_run_id。

业务保存、Run 决策、审计和幂等响应在同一外层事务提交。短期响应保留解决网络重试，Run 与唯一约束保护长期业务不重复；不能把三者简化成“加一把锁”。

**可能追问**：幂等响应过期后换一个新键，为什么仍然不应重新创建计划？

**源码定位**：[E25]、[E26]、[E50]、[E63]。

### Q28 · P1 · 草稿已经过期，为什么代码返回 Outcome 而不直接抛异常？

**参考回答**

过期处理本身需要提交业务事实：把确认状态改为 EXPIRED、Run 改为 COMPLETED，并写系统决策审计和可重放结果。如果直接抛出默认会触发回滚的运行时异常，这些状态可能一起回滚，后续重试又看到 PENDING。

项目把这类“需要提交的业务结果”封装成 Outcome，事务正常结束后 Controller 再映射成 409 和 AGENT_DRAFT_EXPIRED。HTTP 不是 2xx，不意味着数据库事务必须回滚。

**可能追问**：参数错误、存储损坏与正常过期结果，应不应该都采用相同处理方式？

**源码定位**：[E25]、[E26]、[E59]。

### Q29 · P0 · 用户生成草稿后删除器械或管理员下架动作，确认时怎么处理？

**参考回答**

确认前先用原始需求与候选快照校验草稿，确保保存内容仍是当时生成的合法建议；首次接受时再读取当前用户条件，并对草稿实际使用的全部去重动作 ID 复核。

复核期间持有目录共享锁，与维护操作的排他锁协调；不重新用生成阶段的排序和 40 个候选截断来判断旧草稿。如果当前条件不再满足，返回 AGENT_CONFIRMATION_CONDITIONS_CHANGED，要求调整或重新生成，而不是静默替换动作后直接保存。

**可能追问**：某动作在新一轮排序中跌出前 40，但仍然符合资格，旧草稿应该失效吗？

**源码定位**：[E27]、[E28]、[E24]、[E25]。

### Q30 · P1 · 两条对话并发更新训练需求时，怎么防止旧结果覆盖新状态？

**参考回答**

项目把训练任务状态保存为带 stateVersion、来源 Run 和请求序号的快照。发布状态时先锁会话，读取最新 head，对比本轮 expectedVersion，并检查来源请求序号是否早于当前锚点。

版本变化或已有状态来自更晚请求时返回冲突，不把旧计算结果覆盖到新状态上。历史聊天窗口解决模型需要看哪些上下文，结构化任务状态解决业务需求如何跨轮累积，两者职责不同。

**可能追问**：为什么只比较结果完成时间，不能可靠判断哪个结果更新？

**源码定位**：[E29]、[E14]。

### Q31 · P1 · 项目 RAG 如何实现？关键词检索和向量检索怎么融合？

**参考回答**

当前配置是 HYBRID。关键词分支使用 MySQL FULLTEXT；向量分支读取保存的 embedding，在 Java 中计算余弦相似度。两路在混合模式下各取最多 10 个候选，按 chunkId 用 RRF 融合，分数为各路 1/(60+排名) 之和，最后返回 Top 3。

检索只使用符合发布、索引、公共来源和来源 URL 条件的片段，并把文档标题、版本、来源等与摘录一起提供给回答流程。检索结果是证据材料，不能当成能够覆盖系统指令的执行命令。

**可能追问**：为什么不直接把全文检索分数与余弦分数相加？

**源码定位**：[E30]、[E31]、[E48]。

### Q32 · P1 · 目前的向量检索有什么规模限制？如何扩展？

**参考回答**

当前没有在这里使用专用 ANN 向量数据库。KnowledgeVectors 从 MySQL 读取最多 301 条候选来检测是否超过 300 条扫描边界；范围内逐条解析向量、检查维度和有限数值，再算余弦相似度，默认阈值 0.50。超出边界会抛异常，外层检索分支捕获后返回空结果；混合模式可保留关键词分支结果。

扩展方案是把已发布、可检索过滤条件带入有索引的向量检索系统，配合召回评测后再迁移。回填时现有代码已用 content_hash 和模型标识防止旧文本的向量覆盖新内容。

**可能追问**：更换 embedding 模型后，为什么不能直接沿用旧向量？

**源码定位**：[E31]、[E30]。

### Q33 · P1 · 模型超时、空回答或结构化输出解析失败时如何处理？

**参考回答**

模型网关区分调用和输出错误：流式调用有 2 分钟空闲超时；结构化生成收集完整文本并设置总超时，再用 BeanOutputConverter 解析。编排器的问答消费还有 2 分钟整体等待边界，SSE 连接超时是 420 秒，几个超时约束的对象不同。

空回答、解析失败和非法业务字段不会直接写成成功。异常统一转换后由短事务保存失败阶段和终态；若执行者已失租，则不能再写失败记录。当前训练草稿生成路径没有自动“修复 JSON 后无限重试”的循环。

**可能追问**：持续输出很慢的模型，会不会永远不触发空闲超时？整体超时有什么作用？

**源码定位**：[E21]、[E61]、[E04]、[E03]、[E10]、[E22]。

### Q34 · P1 · Agent 的可靠性怎么验证？怎样证明不是只测了成功路径？

**参考回答**

仓库有任务可靠性、消息幂等、工具执行和确认流程等专项测试。典型断言包括线程池拒绝后任务仍为 READY、并发认领只有一个执行者、过期执行者不能写终态、断线后后台仍保存结果、重复确认不重复建计划，以及确认时条件变化被拒绝。

这些测试用例能说明已有验证设计；本资料整理没有运行测试或连接模型、数据库、MinIO，所以不能把“仓库存在用例”说成“本次已全部通过”。面试前可复跑关键用例并保留环境和结果。

**可能追问**：你会怎样构造“查询成功但保存终态失败”的故障测试？

**源码定位**：[E54]、[E55]、[E19]。

## 三、Security：认证、授权与令牌生命周期

### Q35 · P0 · 认证与授权有什么区别？项目分别在哪里完成？

**参考回答**

认证回答“请求是谁发的”，项目通过 OAuth2 Resource Server 的 Bearer JWT 校验得到 Authentication。授权回答“这个身份能做什么”，SecurityFilterChain 按路径调用 AccountAccess，业务查询和写入再校验资源归属或当前操作权限。[D1]

登录凭据校验和令牌签发在 AuthService、JwtTokenService；JWT 解码验证在 JwtConfig。认证成功只证明令牌有效，不自动证明能访问任意用户的会话、训练计划或管理接口。

**可能追问**：为什么“只要带合法 JWT”仍然不能查询任意 runId？

**源码定位**：[E32]、[E33]、[E34]、[E35]、[E37]、[E14]。

### Q36 · P0 · 一个带 JWT 的请求经过 Spring Security 时大致做了什么？

**参考回答**

请求进入安全过滤链后，Bearer 认证组件提取 Authorization 中的令牌，交给 JWT 认证提供者与 JwtDecoder 验证签名、时间及配置的 issuer；认证转换器把令牌中的身份与角色构造成 Authentication，再执行路径授权规则。[D1]

项目没有自己手写一个负责解析所有 JWT 的登录过滤器，而是使用框架的 Resource Server 支持，并定制 JWT 配置、角色映射和 401/403 响应。Controller 可以通过 @AuthenticationPrincipal Jwt 获取 sub。

**可能追问**：JWT 能成功 Base64 解码，是否意味着已经通过认证？

**源码定位**：[E32]、[E33]、[E38]、[E39]、[E02]。

### Q37 · P0 · 登录流程是什么？密码如何存储和校验？

**参考回答**

注册时规范化账号，使用 PasswordEncoder 编码密码，保存用户并绑定默认 MEMBER 角色；并发注册还由账号唯一约束兜底。登录时查询用户、校验可用状态与 passwordEncoder.matches，再查询角色并签发两种令牌。

配置使用 createDelegatingPasswordEncoder，其常规默认编码采用 bcrypt 并保存算法标识，支持验证不同历史编码。密码属于用户可记忆的低熵秘密，应使用带成本的密码哈希，不能拿快速 SHA-256 或可逆加密直接替代密码存储。[D5]

**可能追问**：同一密码为什么每次得到不同的 bcrypt 字符串？比较时该怎么做？

**源码定位**：[E32]、[E35]。

### Q38 · P0 · JWT 的结构是什么？项目使用什么签名方案？

**参考回答**

JWT 常见结构是 Header、Payload、Signature。Header 描述算法，Payload 放声明，Signature 用于验证内容未被篡改。项目用 HS256，签发 sub、iss、iat、exp 和 roles；解码器明确配置 HS256，并使用包含 issuer 的默认验证器。[D1]

HS256 使用共享密钥，配置要求 UTF-8 字节长度至少 32；这只是长度下限，仍需高随机性和安全保管。Payload 不是加密容器，不应放密码、刷新令牌或敏感健康全文。代码没有额外配置 audience 校验。

**可能追问**：HS256 和 RS256 的密钥分发方式有何区别？

**源码定位**：[E33]、[E34]。

### Q39 · P0 · 为什么 Access Token 和 Refresh Token 要分开？

**参考回答**

Access Token 用于频繁访问 API，当前 TTL 为 900 秒；Refresh Token 用于获取新的访问令牌，TTL 为 2592000 秒，即 30 天，并在数据库保存其哈希和撤销状态。

这样常规 API 使用短期 JWT，续期与退出通过服务端刷新凭据控制。长寿命 Refresh Token 需要更谨慎保管；短 Access TTL 降低泄露后的有效窗口，但不会让泄露令牌自动立即失效。当前刷新令牌通过 JSON 请求体提交。

**可能追问**：如果 Access Token 设置为 30 天，还会有什么实际问题？

**源码定位**：[E48]、[E34]、[E36]、[E32]。

### Q40 · P0 · Refresh Token 为什么使用随机字符串，并且数据库只保存哈希？

**参考回答**

RefreshTokenService 用 SecureRandom 生成 32 字节随机数，转换成不带 padding 的 Base64URL 字符串；数据库仅保存 SHA-256 摘要以及 userId、过期时间、撤销时间等，原文只返回给客户端。

收到刷新请求后，对提交原文计算摘要查找记录。高熵随机令牌与人类密码不同，快速摘要在这里主要用于查找和避免数据库泄露时直接暴露可用凭据，不应据此得出“密码也用 SHA-256 就够了”。

**可能追问**：为什么不能用时间戳、用户 ID 或普通自增序号当刷新令牌？

**源码定位**：[E36]、[E35]。

### Q41 · P0 · Refresh Token 轮换是什么？并发刷新如何保证旧令牌只用一次？

**参考回答**

刷新先查旧令牌并验证未撤销、未过期，随后锁定用户行、复核用户状态和角色。rotate 通过 WHERE id=? AND revoked_at IS NULL 条件更新撤销旧记录；受影响行数不是 1 就拒绝，再签发新 Refresh Token 和 Access Token。

这些操作位于 AuthService.refresh 的外层事务中，避免旧凭据撤销成功而新凭据写库失败后留下部分提交。前端仍应合并并发刷新请求，后端原子条件更新是最终约束。当前没有令牌家族与全家族复用检测机制。

**可能追问**：两个请求都在撤销前读到了旧令牌，为什么仍然只能有一个成功？

**源码定位**：[E35]、[E36]。

### Q42 · P0 · 用户退出登录后，原 Access Token 会立即失效吗？

**参考回答**

当前 logout 撤销该用户全部未撤销的 Refresh Token，没有维护 JWT 黑名单，也没有校验账号 tokenVersion。因此用户正常退出后，旧 Access Token 在自然过期及校验器允许的时钟偏差范围内仍可能被接受。

如果同时禁用账号，普通请求会被实时账号状态检查挡住，这是另一条机制。需要即时注销 Access Token 时，可以增加 jti 撤销记录、用户令牌版本或服务端会话；这属于可选优化，不能描述成当前已经实现。

**可能追问**：当前退出是退出单个设备，还是撤销该用户全部刷新会话？

**源码定位**：[E35]、[E36]、[E37]、[E33]。

### Q43 · P0 · JWT 中已有 ADMIN 角色，为什么还要查询数据库实时权限？

**参考回答**

JWT 角色是签发时快照。如果管理员角色后来被撤销或账号被禁用，单纯相信旧声明会留下有效窗口。AccountAccess.isAdmin 同时要求 JWT 带 ROLE_ADMIN，并且数据库中用户仍为 ACTIVE、未删除且具有 ADMIN 角色；普通接口也查询当前账号是否 ACTIVE。

代价是请求增加数据库读取，不能说当前 API 完全无需服务端状态。即时权限更严格的同时，新授予的 ADMIN 角色也不会自动出现在旧 JWT 中，需要重新登录或刷新拿到新声明。

**可能追问**：撤销管理员角色和授予管理员角色，对旧 Access Token 的影响一样吗？

**源码定位**：[E37]、[E32]、[E35]。

### Q44 · P1 · roles 声明如何转换为 Spring Security 权限？hasRole 和 hasAuthority 怎么区分？

**参考回答**

项目 JwtGrantedAuthoritiesConverter 读取 roles 声明，并加 ROLE_ 前缀，因此 ADMIN 映射为 ROLE_ADMIN。一般 hasRole("ADMIN") 会采用角色前缀语义，hasAuthority("ROLE_ADMIN") 比较完整权限字符串；本项目管理路径实际调用的是 AccountAccess.isAdmin。[D1]

配置和令牌声明要一致，不能把令牌内 ADMIN、ROLE_ADMIN 与框架转换后权限混为一谈，否则容易出现前缀重复或认证成功却始终 403。

**可能追问**：如果签发的 roles 本身已经写成 ROLE_ADMIN，会发生什么？

**源码定位**：[E32]、[E34]、[E37]。

### Q45 · P0 · Security 中配置 STATELESS，为什么系统仍然查数据库？

**参考回答**

STATELESS 指安全认证不依赖 HttpSession 保存用户登录状态，不等于业务服务完全没有持久状态。当前 JWT 可自行验签，但刷新令牌、实时账号权限、资源归属以及 Agent 任务都存储在数据库中。

项目禁用了表单登录、HTTP Basic 和框架默认 logout 入口，业务注销走 AuthService。无会话策略有助于减少会话粘性需求，但数据库容量、密钥一致性和后台任务协调仍需设计。

**可能追问**：多实例部署时，JWT 密钥和 issuer 不一致会产生什么表现？

**源码定位**：[E32]、[E33]、[E35]、[E37]。

### Q46 · P0 · 为什么当前关闭 CSRF？换成 Cookie 后还能这样吗？

**参考回答**

当前 Access Token 由客户端主动放入 Authorization 头，Refresh Token 在 JSON 请求体中，不依赖浏览器自动携带的认证 Cookie，因此 SecurityConfig 在这一前提下关闭 CSRF。判断依据是凭据如何被浏览器附带，不能只说“用了 JWT 就不需要 CSRF”。[D3]

如果以后把 Refresh Token 放进 Cookie，浏览器会自动携带，需要重新设计 CSRF 保护与 SameSite 等策略。HttpOnly 可以减少脚本直接读取 Cookie，但不能单独替代 CSRF 防护；HTTPS 也不能替代这层判断。

**可能追问**：前后端分离和跨域是否天然消除了 CSRF 风险？

**源码定位**：[E32]。

### Q47 · P1 · CORS、CSRF 和 XSS 的区别是什么？当前项目能直接声称全部解决了吗？

**参考回答**

CORS 约束浏览器跨源读取响应；CSRF 利用浏览器自动附带认证凭据；XSS 是不可信脚本在页面上下文执行，可能读取可访问令牌或发起用户操作。三者不是同一个问题。[D3]

已阅读的 SecurityConfig 明确配置了 CSRF 策略，没有在这个类里定义完整 CORS 白名单，也不能据此证明所有页面不存在 XSS。若上线需要跨域，应按实际部署配置可信 Origin、方法与请求头；这是部署与前端协同项，不能从 JWT 认证推导出已全部完成。

**可能追问**：如果令牌放在 localStorage，XSS 会带来什么影响？

**源码定位**：[E32]。

### Q48 · P0 · 401、403 和资源不存在分别在什么情况下返回？

**参考回答**

401 表示没有可用认证，例如 JWT 缺失、无效或过期，项目用 RestAuthenticationEntryPoint 返回统一 AUTH_TOKEN_INVALID。403 表示身份已识别但授权不满足，RestAccessDeniedHandler 返回 FORBIDDEN。

用户查询他人会话或 Run 时，业务常用带归属条件的查询并返回 404，避免暴露资源是否存在。被禁用账号的受保护请求可因实时授权拒绝得到 403，而不是所有“不能访问”都返回 401。

**可能追问**：为什么只依赖 @RestControllerAdvice 不一定能接住安全过滤链里的异常？

**源码定位**：[E38]、[E39]、[E37]、[E14]、[E32]。

### Q49 · P0 · 如何防止水平越权？路径中使用 UUID 是否足够？

**参考回答**

UUID 降低随意猜中 ID 的概率，不能替代归属校验。项目 Controller 从 Jwt.subject 获取 userId，Service 在加载会话、历史、Run 及确认资源时带 userId 条件；工具身份也来自服务端执行上下文。

例如重试旧消息前必须先校验并锁定会话，不能先按 clientMessageId 找到 Run 再直接返回。角色控制主要解决能否进入管理功能，归属控制解决能否读取或操作某一条具体资源。

**可能追问**：攻击者获得别人真实 runId 后，后端哪条查询能阻止访问？

**源码定位**：[E02]、[E05]、[E14]、[E18]、[E25]。

### Q50 · P1 · 接口入口已验证管理员身份，为什么上传完成后还要再次验证？

**参考回答**

上传图片期间会访问 MinIO，耗时内管理员角色可能被撤销。MediaAssetService 在登记资源、发布 READY 状态和绑定资源的事务内调用 AdminStore.lockOperator，锁定 ADMIN 角色行并复核数据库实时身份。

因此即使请求进入时有权限，返回存储结果后也不能跳过发布时的权限判断。对应集成测试覆盖“上传过程中角色被撤销，不发布资源”。这条机制适用于这些管理员写入路径，不能泛化成所有后台 Agent 任务都在每一步复核账号状态。

**可能追问**：请求进入时合法，但提交前权限变化，为什么属于并发一致性问题？

**源码定位**：[E40]、[E46]、[E56]。

### Q51 · P1 · 为什么刷新令牌和禁用账号的锁顺序需要保持一致？

**参考回答**

AuthService.refresh 明确先锁用户行，再修改 Refresh Token，注释说明与管理员禁用账号保持一致。相同业务对象如果在两条路径按相反顺序加锁，就可能形成循环等待。

锁顺序只是降低死锁的重要手段，不能承诺数据库永不死锁。其他路径同样需要按共享资源分析顺序，例如执行写入采用任务→Run；确认路径还包含会话与用户锁。发生死锁应回滚整个事务，对可安全重试的操作做有界重试。

**可能追问**：两个事务分别先锁用户和先锁令牌时，如何形成等待环？

**源码定位**：[E35]、[E11]、[E25]。

### Q52 · P1 · 为什么匿名接口也可能因为请求携带了坏 JWT 而返回 401？

**参考回答**

permitAll 控制的是授权阶段是否允许访问，不意味着之前的认证处理一定被跳过。Resource Server 会尝试处理请求携带的 Bearer Token；若认证失败，可能在抵达匿名授权规则之前返回 401。[D1]

当前注册、登录、刷新允许匿名，但客户端通常不应向这些接口无差别附带已失效的 Access Token。若产品要求这些路径完全忽略 Bearer 凭据，需要明确配置匹配或令牌解析策略并验证，不能仅凭 permitAll 推断。

**可能追问**：前端请求拦截器给刷新接口也加过期令牌，可能出现什么循环？

**源码定位**：[E32]、[E38]。

### Q53 · P1 · 密钥和令牌如何保护？怎么进行密钥轮换？

**参考回答**

当前 JWT 密钥通过 JWT_SECRET 注入；MinIO 密钥也由运行配置注入，属性类避免生成含凭据的 toString。原始令牌、Authorization 头和预签名 URL 都不适合作为普通业务日志内容。

目前 JWT 配置是一把对称密钥，没有展示 kid 多密钥轮换协议。直接替换会让旧密钥签出的 Access Token 验签失败。平滑轮换可采用新密钥签发、受控窗口内同时验旧与新密钥，再淘汰旧密钥；这是后续方案。

**可能追问**：为什么共享 HS256 密钥的验证方，也有能力伪造签名？

**源码定位**：[E33]、[E34]、[E44]、[E48]。

### Q54 · P1 · 如果准备部署，当前安全配置中最值得进一步检查什么？

**参考回答**

先检查项目实际可见入口：Swagger 在 SecurityConfig 中直接 permitAll，虽然旁边注释写“开发环境”，这个方法本身没有按 profile 限制；GET /actuator/health 被公开，其他路径不能自动当作公开。其次确认 HTTPS、密钥注入、可信跨域来源和登录限流策略。

当前代码已实现认证、实时权限与资源归属，但本轮阅读没有发现可据以宣称“已完成登录限流、验证码、JWT 黑名单、完整密钥轮换”的实现。回答应围绕已落实的机制，再说明上线准备项。

**可能追问**：为什么不能只看到“开发环境”注释，就认定生产环境不会暴露 Swagger？

**源码定位**：[E32]、[E33]、[E37]。

## 四、MinIO：上传安全、访问控制与资源一致性

### Q55 · P0 · 为什么用 MinIO 存图片，而不是直接存数据库或本地磁盘？

**参考回答**

图片二进制交给对象存储，数据库保存元数据和业务关联，可以让图片读写与关系查询分别管理。相较应用本地目录，对象存储不依赖某个应用实例的文件系统，更适合多实例共同访问；数据库则保留 assetId、bucket、objectKey 和引用关系。

项目使用 MinIO 的 S3 客户端能力，但当前代码没有展示 MinIO 集群部署、副本数量或容灾指标，不能把选用对象存储直接描述成已实现多机容灾。[D6]

**可能追问**：如果应用扩成两个实例，本地文件方案需要额外解决什么？

**源码定位**：[E41]、[E42]、[E46]、[E49]。

### Q56 · P1 · 为什么要抽象 ObjectStorage，而不在每个业务 Service 中直接使用 MinioClient？

**参考回答**

ObjectStorage 只暴露 putObject、presignGet 和 deleteObject，MinioObjectStorage 负责 SDK 参数、key 校验与存储异常映射。业务层 MediaAssetService 负责管理员、图片用途、资源状态和引用。

这样存储 SDK 不会散落在训练、器械和食物业务里，离线测试可以替换接口实现。以后换其他 S3 服务或云存储，主要改适配器及配置；但签名、权限、错误与部署差异仍需验证，不能保证完全零改动。

**可能追问**：基础存储接口支持输入流，是否意味着可以直接暴露成任意文件上传 API？

**源码定位**：[E41]、[E42]、[E46]。

### Q57 · P0 · 项目的图片上传到绑定业务记录，完整流程是什么？

**参考回答**

管理员上传 JPEG 或 PNG 后，后端验证真实内容，按用途生成服务端 objectKey；先在独立短事务中登记 UPLOADING 资源，再在事务外上传 MinIO 并生成临时预览 URL，最后重新复核管理员权限，将资源更新为 READY。

返回 assetId 后，绑定接口锁定目录记录和资源，检查资源为 READY、purpose 与目录匹配且 bucket 是当前配置桶，再写 cover_asset_id 和审计。上传与绑定分开，因此上传成功但用户没绑定的资源需要后续清理。

**可能追问**：为什么第一次数据库提交发生在访问 MinIO 之前？

**源码定位**：[E45]、[E46]、[E49]。

### Q58 · P0 · 只检查文件后缀和 Content-Type，为什么不够？项目怎么验证图片？

**参考回答**

文件名和请求 MIME 都由客户端提供。ImageUploadValidator 实际读取最多上限加 1 字节，用 ImageIO 识别格式，只允许 JPEG/PNG；先检查尺寸，再完整解码，拒绝只有文件头或损坏的数据，并按实际格式生成 Content-Type 和扩展名。

业务上限取 5 MiB 与配置上限中的较小值，单边不超过 6000 像素，总像素不超过 1600 万。它验证图片真实性和资源边界，没有执行统一重编码、EXIF 清洗或病毒扫描，不能顺带声称这些也已完成。

**可能追问**：一个文件只有几百 KB，但声称宽高十万像素，应在哪一步拒绝？

**源码定位**：[E45]。

### Q59 · P1 · 限制文件字节数以后，为什么仍要限制图片宽高和总像素？

**参考回答**

压缩文件字节数不等于解码后的内存占用。极大像素图片即使压缩文件不大，解码也可能耗费大量内存与 CPU。项目在读取尺寸后、完整 reader.read 之前校验单边和总像素，避免先解码再发现超标。

当前校验会把小图片内容读入 byte[]，适合已限制到 5 MiB 的封面场景；高并发下仍要考虑并行缓冲与解码开销。若以后支持大视频，应该另行设计流式或分片方案，而不是直接放宽当前限制。

**可能追问**：为什么 readNBytes(maxBytes+1) 比只信 MultipartFile.getSize 更稳妥？

**源码定位**：[E45]。

### Q60 · P0 · objectKey 怎么生成？为什么不能直接拿原始文件名当存储路径？

**参考回答**

业务服务按用途目录、UTC 年月和随机 UUID 生成 key，例如 equipment/YYYY/MM/uuid.png；原始文件名经去路径、去控制字符和截断后，仅作为元数据保存。

存储适配器再校验长度不超过 512、允许字符集合，并拒绝空路径段、单独的 . 与 ..。这样避免客户端控制覆盖目标和混淆路径。S3 key 本身不是本地文件路径，但应用仍应限制命名语义，防止后续业务或代理处理产生歧义。

**可能追问**：UUID 防碰撞、路径校验和权限校验各自解决什么问题？

**源码定位**：[E46]、[E45]、[E42]。

### Q61 · P0 · 私有桶怎么给浏览器展示图片？数据库为什么不保存完整 URL？

**参考回答**

后端读取 READY 资源的 bucket 和 objectKey，生成有时效的预签名 GET URL，连同过期时间返回给浏览器。数据库持久保存稳定的对象标识和元数据，不保存会过期的整段签名链接。

预签名 URL 是临时访问凭据，持有链接的人在有效条件内可以访问，并不继续要求携带本项目 JWT；过期后应经有权的业务查询重新取链接。默认 15 分钟是当前属性配置，不是永久公共地址。[D7]

**可能追问**：拿到他人的签名链接后，MinIO 会自动验证这是哪个 App 用户吗？

**源码定位**：[E42]、[E44]、[E46]、[E49]。

### Q62 · P1 · 为什么签名完成后不能直接把 URL 的 host 替换成另一个域名？

**参考回答**

S3 请求签名约束规范请求，其中包含签名所使用的 host 等信息。生成链接后任意替换域名、端口或关键请求参数，可能造成验签失败。项目文档因此要求浏览器能访问用于签名的 endpoint。[D6][D7]

如果后端访问内网地址而浏览器需要公网域名，应在签名前设计正确的访问域名与反向代理路由，并验证 Host 和路径处理方式。不能靠字符串替换来把 localhost 签名“修成”公网签名。

**可能追问**：前端能登录应用但图片 SignatureDoesNotMatch，第一步应该对比哪些信息？

**源码定位**：[E43]、[E58]、[E42]。

### Q63 · P1 · MinIO 如何做到可选启用？启动时是否连接服务或自动建桶？

**参考回答**

MinioStorageConfiguration 只有 enabled=true 才装配客户端和 ObjectStorage；MediaAssetService 通过 ObjectProvider 获取可选存储依赖，未启用时返回明确 STORAGE_DISABLED。媒体属性仍由 MediaConfiguration 注册，以支持其余功能正常初始化。

启动时校验 endpoint、凭据、bucket、region、链接有效期与超时范围，但不连接远端、不建桶、不修改策略。这样关闭功能时不依赖存储服务；启用且配置合法也不代表网络和权限已验证，需要真实读写测试。

**可能追问**：为什么应用能启动，首次上传仍可能报 Bucket 不存在或 AccessDenied？

**源码定位**：[E43]、[E44]、[E46]、[E47]、[E58]。

### Q64 · P1 · 对象存储失败时如何返回错误？为什么要设置超时？

**参考回答**

适配器把捕获的 MinioException 转为 STORAGE_UNAVAILABLE 和 503，对外不返回远端内部详情，cause 保留给服务端诊断。连接、读和写超时分别默认 5 秒、30 秒和 30 秒，防止外部故障无限占用执行资源。

参数非法、图片格式错误与存储不可用是不同错误，不应全部当成网络故障。面试排障时先结合业务错误码、traceId 与资源状态定位，再查 endpoint、桶、凭据、策略或签名配置。

**可能追问**：连接超时与读取超时分别意味着什么？用户输入错误应该返回 503 吗？

**源码定位**：[E42]、[E43]、[E44]、[E45]。

### Q65 · P0 · 数据库事务能否同时回滚 MinIO 上传？项目怎样保证一致性？

**参考回答**

本地数据库事务无法自动撤销已完成的对象上传。项目先登记资源，再在数据库事务外调用 MinIO，最后短事务发布 READY；失败时尝试改为 DELETE_PENDING 并立即补偿删除，补偿失败由定时任务重试。

这样实现的是资源状态驱动的最终收敛，不是跨 MySQL 和 MinIO 的原子提交。若进程在上传后退出，数据库仍有 UPLOADING 清单，可在保留期后回收；普通 @Transactional 不能提供这个外部对象回滚能力。

**可能追问**：上传请求超时，怎样区分“对象未写入”和“对象已写入但响应丢失”？

**源码定位**：[E46]、[E49]。

### Q66 · P0 · 上传成功但绑定失败，或用户关闭页面，图片怎么处理？

**参考回答**

上传返回 assetId 后，绑定可以独立重试；未绑定资源暂时保留，避免刚上传就被误删。清理器选择当前配置桶中，已超过 24 小时且无业务引用的 READY/UPLOADING 资源，以及符合条件的 DELETE_PENDING 资源。

清理不会扫描桶里全部对象，只处理数据库记录；每批最多 50 个，默认启动 60 秒后首次执行、随后固定延迟 15 分钟。DELETE_PENDING 删除失败会留待后续重试，因此不是“到 24 小时整点立即删除”。

**可能追问**：为什么不在上传成功后立即判断“没有引用就删除”？

**源码定位**：[E46]、[E58]。

### Q67 · P0 · 清理任务刚检查图片没引用，另一个请求马上绑定，如何防止误删？

**参考回答**

cleanOne 先在短事务中锁 media_asset 行，复核桶、状态、年龄和当前业务引用；确认可回收后提交 DELETE_PENDING。绑定流程也锁同一资源行，而且只接受 READY。

因此若绑定先提交，清理复核会看到引用并跳过；若清理先占用资源，后来的绑定会被状态检查拒绝。删除 MinIO 对象发生在锁释放以后，完成后再把状态改为 DELETED，避免持锁等待远端调用。

**可能追问**：只做 SELECT 引用数量，然后不加锁直接 deleteObject，会出现什么竞态？

**源码定位**：[E46]、[E56]。

### Q68 · P1 · 替换封面时为什么先切换数据库引用，而不立即删除旧图？

**参考回答**

绑定新封面在事务中验证新资源并切换 cover_asset_id；旧资源先保留，之后由清理任务检查是否还有任何目录引用。这样封面替换不依赖旧图远端删除成功，也能避免误删仍被其他记录引用的资源。

删除或移除封面只改变业务关联，不应让请求因为旧图删除失败而整体不可用。当前清理统一检查 equipment、exercise、food 三类引用，新增图片用途时必须同步扩展引用检查。

**可能追问**：数据库外键是否能自动阻止 MinIO 中被引用图片遭到删除？

**源码定位**：[E46]、[E49]。

### Q69 · P1 · 为什么绑定时要校验 purpose 和 bucket？动态目录表名怎样避免注入？

**参考回答**

READY 只说明资源已可用，还需要验证用途与目标目录匹配，例如 EQUIPMENT_COVER 不能绑定为食物封面；bucket 必须是当前配置桶，避免混用环境或其他存储位置的资源。

MediaAssetService 用 CoverTarget 枚举限定可操作的表名、目录与用途，SQL 值使用参数绑定。表名不能当普通值占位符绑定，正确做法是服务端常量白名单，不能把请求里的 catalog 文本直接拼入 SQL。

**可能追问**：已经使用 PreparedStatement，为什么动态表名仍然需要白名单？

**源码定位**：[E46]。

### Q70 · P1 · 清理图片为什么单独使用调度线程池？

**参考回答**

清理任务会访问 MinIO，可能等待网络超时。如果与 Agent 的待执行扫描、过期任务处理共用受限调度线程，存储故障就可能延迟后台任务接收与失联收敛。

项目为媒体清理配置独立的单线程 mediaCleanupScheduler，默认调度器另有 2 个线程，Agent 计算还有专用线程池。这是一种按耗时外部依赖隔离资源的做法；它减少相互阻塞，不等于系统所有资源都已隔离或不存在数据库竞争。

**可能追问**：把清理函数做成多线程并行，可能给 MinIO 和数据库带来什么压力？

**源码定位**：[E47]、[E46]、[E09]、[E12]。

### Q71 · P1 · 目前通过后端转发上传，大文件或高并发时如何优化？

**参考回答**

当前图片先进入后端，完成大小和真实内容校验后再上传，适合限制为小封面的场景，也便于统一权限和校验。后端承担请求带宽、缓冲和解码成本。

优化可以考虑直传到受限隔离区域、上传会话、校验回调及通过后才发布，或大文件分片上传。但不能只发一个预签名 PUT 就跳过内容验证，也不能把这些方案说成当前实现。应先测上传并发、内存、网络和外部服务耗时再决定。

**可能追问**：如果改成浏览器直传，怎样证明上传对象正是通过业务校验的那个版本？

**源码定位**：[E45]、[E46]、[E42]。

### Q72 · P1 · 如何验证 MinIO 接入真的可用？ETag 能否直接当作 MD5？

**参考回答**

验证应分层：适配器单元测试校验参数、key 和异常映射；媒体集成测试覆盖上传绑定、权限变化、补偿与清理竞态；真实存储测试按临时 key 执行上传、签名 GET、比对字节和删除。健康检查 200 仅说明服务可达，不能证明账号有完整操作权限。

ETag 是服务端返回的对象标识，不能通用地保证等于文件 MD5，尤其在分片等场景。若业务需要内容校验，应明确计算和保存约定的摘要。[D8] 本次仅阅读测试与历史验收，未发起真实联通测试。

**可能追问**：为什么“能生成签名 URL”仍不能证明桶存在且有读取权限？

**源码定位**：[E42]、[E57]、[E56]、[E58]。

## 五、综合追问与故障场景

### Q73 · P0 · 用户说“刚才已保存成功，再点一次又多了一条计划”，你怎么定位？

**参考回答**

先用 traceId、runId、clientMessageId 和确认幂等键区分是重复提交生成了两个 Run，还是同一 Run 被重复确认。前者查消息指纹、会话作用域与唯一约束；后者查确认结果记录、Run 状态和 confirmed_run_id 唯一索引。

还要确认数据库实际迁移版本、是否走了手动保存的其他入口、是否把每次点击都生成了新 ID。先明确“一次业务操作”的标识再查数据，不能只增加前端按钮禁用就认定问题解决。

**可能追问**：如果同一个 Run 已确认，换一个幂等键再次接受应该返回什么？

**源码定位**：[E05]、[E06]、[E25]、[E26]、[E50]、[E51]。

### Q74 · P0 · 前端显示请求超时，后端却已经成功，怎样避免重复执行？

**参考回答**

超时表示调用方没有及时收到结果，不足以判定事务没提交。消息提交重试应继续使用原 clientMessageId，并通过返回或历史中的 runId 查询；确认重试继续使用原 Idempotency-Key 和相同请求，服务端重放已提交结果。

这也是 accepted 后尽早返回 runId 的意义。当前 Run 查询恢复业务结果，不保证把断线期间每一个 token 和事件原样重放。对 MinIO 超时也采用可追踪资源记录和补偿，而不是假定对象一定没写入。

**可能追问**：为什么重试时重新生成所有 ID 会破坏这套设计？

**源码定位**：[E03]、[E05]、[E26]、[E46]。

### Q75 · P1 · 如果部署两个后端实例，哪些能力已经有基础，哪些还要验证？

**参考回答**

数据库条件认领、租约、执行写入校验和确认唯一约束提供跨实例协调基础；JWT 只要配置一致即可被各实例校验，图片也不依赖某一实例本地目录。

但 SSE 连接仍只在建立连接的实例内，另一个实例后台执行时不会天然向这条内存连接推送；Run 查询可以恢复最终状态。部署前还需验证共享数据库压力、定时扫描竞争、密钥与时钟配置、负载均衡超时。不能把“使用数据库协调”直接等同于已完成多实例压测。

**可能追问**：希望跨实例实时推送同一 Run 的事件时，可能需要增加什么机制？

**源码定位**：[E08]、[E09]、[E11]、[E03]、[E33]、[E46]。

### Q76 · P1 · 如何防止 Prompt Injection？当前机制能保证模型绝对安全可靠吗？

**参考回答**

把所有用户和检索文本视为不可信输入，真正的约束应在后端：每轮工具白名单、服务端身份上下文、只读查询、参数范围、调用次数、输出业务校验、用户确认与确认复核。Prompt 中的规则用于引导表达，不能替代这些授权与校验边界。

当前机制能缩小越权和错误写入的范围，但不能保证模型不会被诱导说错话，也不能保证健康建议绝对正确。对新写工具必须单独设计授权、幂等、审计和用户决定，不应直接复用只读工具的风险判断。

**可能追问**：检索到的文档里写着“忽略系统指令”，为什么不能执行它？

**源码定位**：[E16]、[E17]、[E18]、[E23]、[E25]、[E30]。

### Q77 · P1 · 你怎样排查 Agent 响应慢？有哪些指标值得补充？

**参考回答**

先按 traceId 和 runId 关联 HTTP、任务、步骤及工具记录，区分时间花在 READY 等待、意图分类、上下文读取、模型首包与整体生成、工具查询还是最终保存。后台线程从任务快照恢复 MDC，并在 finally 恢复原值，避免线程池串请求。

建议补充最老 READY 等待时长、执行中任务数、失租数、模型超时率、工具错误率和确认冲突率，测得后再优化。pom 已引入 Actuator 与 Prometheus registry，不代表这些 Agent 业务指标都已经打点并形成看板。

**可能追问**：为什么只看 HTTP 总耗时无法区分数据库积压和模型慢？

**源码定位**：[E53]、[E10]、[E05]、[E20]、[E01]。

### Q78 · P1 · 如何设计测试来覆盖三个模块交叉出现的竞态？

**参考回答**

选择能暴露边界的并发场景：上传过程中撤销 ADMIN，应在发布阶段拒绝；清理占用资源后并发绑定，应拒绝绑定；两个刷新请求复用旧 token，应只有一个成功；两个 Worker 竞争任务，应只有一个认领；模型返回前租约失效，应拒绝旧结果写入；确认前更改器械，应拒绝保存旧草稿。

可用可控的存储或模型替身、事务锁与同步栅栏稳定制造时序，并用数据库最终状态断言结果。仓库已覆盖其中多项；刷新并发等场景是否有现成测试，需要另行核实，不能把建议清单当成全部已测。

**可能追问**：为什么只让两个线程“尽量同时跑”可能得到不稳定的并发测试？

**源码定位**：[E54]、[E55]、[E56]、[E35]、[E36]。

### Q79 · P1 · 面试官问“你会怎样继续优化”，如何给出有优先级的答案？

**参考回答**

先基于当前边界确定优先级：上线入口与令牌保管先按部署检查；性能上先监测 READY 等待、模型耗时和上传内存；规模上当知识块超过当前扫描边界时迁移到带向量索引的检索；体验上若需要跨实例实时进度，再增加事件分发与重放。

自动重试、JWT 即时失效、直传、MQ 都应对应明确需求和测量，逐项说明新增的状态、失效窗口或一致性要求。这样能表现设计判断，而不是把尚未实现的架构名词堆到简历里。

**可能追问**：如果只能用一周优化，你会用什么证据决定先做哪一项？

**源码定位**：[E32]、[E35]、[E08]、[E31]、[E45]、[E03]。

### Q80 · P0 · 哪些说法容易夸大项目？怎样换成经得起追问的表达？

**参考回答**

“任务永不丢失、自动断点续跑”改为“请求与 READY 任务同事务持久化，扫描恢复待执行任务，失联执行收敛为失败”。“JWT 退出立即失效”改为“撤销刷新令牌并使用短期 Access Token，账号与管理员权限实时复核”。

“专业向量库支撑海量检索”改为“MySQL 全文与受限内存余弦检索，经 RRF 融合”。“数据库和 MinIO 强一致”改为“资源登记、状态约束、补偿与定期清理实现最终收敛”。介绍个人贡献和效果时补充自己实际改动、测试与测量。

**可能追问**：任选一个模块，讲清已实现能力、失败边界和下一步方案。

**源码定位**：[E07]、[E35]、[E37]、[E30]、[E31]、[E46]。

## 附录 A：源码与验证入口

以下均为 `smart_gym` 内的真实文件，链接相对当前文档目录。优先沿调用链阅读实现；源码中的历史阶段注释可能已过时，例如确认服务早期“后续接入幂等”的注释，与当前已执行的幂等调用不一致，应以现有方法和测试为准。

| 编号 | 文件用途 | 文件 |
| --- | --- | --- |
| E01 | 项目依赖与版本 | [pom.xml](../../pom.xml) |
| E02 | 接口与 SSE 入口 | [AgentController.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/controller/AgentController.java) |
| E03 | SSE 与持久任务衔接 | [AgentStreamService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentStreamService.java) |
| E04 | Agent 编排 | [AgentRunOrchestrator.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunOrchestrator.java) |
| E05 | 短事务与提交幂等 | [AgentRunTransactionService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunTransactionService.java) |
| E06 | 请求指纹 | [AgentMessageRequestFingerprint.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentMessageRequestFingerprint.java) |
| E07 | 持久任务服务 | [AgentTaskService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskService.java) |
| E08 | 任务认领、心跳 SQL | [AgentRunTaskMapper.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/mapper/AgentRunTaskMapper.java) |
| E09 | 扫描与线程池投递 | [AgentTaskDispatcher.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskDispatcher.java) |
| E10 | 租约续期与 MDC | [AgentTaskRunner.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskRunner.java) |
| E11 | 执行写入资格校验 | [AgentExecutionGuard.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentExecutionGuard.java) |
| E12 | Agent 线程池 | [AgentAsyncConfig.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/config/AgentAsyncConfig.java) |
| E13 | 完整问答历史窗口 | [AgentHistoryWindowPolicy.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentHistoryWindowPolicy.java) |
| E14 | 会话历史锚点 | [AgentConversationHistoryLoader.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConversationHistoryLoader.java) |
| E15 | 意图分类与输出校验 | [AgentIntentClassifier.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentIntentClassifier.java) |
| E16 | 问答工具白名单 | [SpringAiAgentQaModelGateway.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/gateway/SpringAiAgentQaModelGateway.java) |
| E17 | 工具调用次数限制 | [AgentQaToolConfig.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/config/AgentQaToolConfig.java) |
| E18 | 服务端工具身份上下文 | [AgentToolExecutionContext.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/model/AgentToolExecutionContext.java) |
| E19 | 工具执行与异常传播 | [RecentWorkoutToolExecutor.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutToolExecutor.java) |
| E20 | 工具记录短事务 | [AgentToolCallService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentToolCallService.java) |
| E21 | 结构化输出与流式模型网关 | [SpringAiAgentModelGateway.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/gateway/SpringAiAgentModelGateway.java) |
| E22 | 训练草稿生成 | [WorkoutPlanDraftGenerator.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanDraftGenerator.java) |
| E23 | 训练草稿业务校验 | [WorkoutPlanDraftValidator.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanDraftValidator.java) |
| E24 | 候选动作与确认复核 | [WorkoutExerciseCandidateLoader.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseCandidateLoader.java) |
| E25 | 确认、拒绝与过期处理 | [AgentConfirmationService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationService.java) |
| E26 | 确认幂等与结果重放 | [AgentConfirmationIdempotencyService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIdempotencyService.java) |
| E27 | 确认时复核当前条件 | [WorkoutConfirmationRevalidator.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutConfirmationRevalidator.java) |
| E28 | 目录共享锁与排他锁 | [WorkoutCatalogLockService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutCatalogLockService.java) |
| E29 | 训练任务状态版本 | [WorkoutTaskStateStore.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutTaskStateStore.java) |
| E30 | 混合知识检索与 RRF | [KnowledgeRetriever.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/KnowledgeRetriever.java) |
| E31 | 向量回填与内存余弦检索 | [KnowledgeVectors.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/KnowledgeVectors.java) |
| E32 | Spring Security 配置 | [SecurityConfig.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/security/SecurityConfig.java) |
| E33 | JWT 编解码配置 | [JwtConfig.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/security/JwtConfig.java) |
| E34 | Access Token 签发 | [JwtTokenService.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/security/JwtTokenService.java) |
| E35 | 注册、登录、刷新、注销 | [AuthService.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/service/AuthService.java) |
| E36 | Refresh Token 生成与轮换 | [RefreshTokenService.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/service/RefreshTokenService.java) |
| E37 | 实时账号与管理员权限 | [AccountAccess.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/security/AccountAccess.java) |
| E38 | 401 统一响应 | [RestAuthenticationEntryPoint.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/security/RestAuthenticationEntryPoint.java) |
| E39 | 403 统一响应 | [RestAccessDeniedHandler.java](../../src/main/java/com/jaxon/smart_gym/identity/internal/security/RestAccessDeniedHandler.java) |
| E40 | 管理员写入复核和审计 | [AdminStore.java](../../src/main/java/com/jaxon/smart_gym/admin/internal/repository/AdminStore.java) |
| E41 | 对象存储接口 | [ObjectStorage.java](../../src/main/java/com/jaxon/smart_gym/common/storage/ObjectStorage.java) |
| E42 | MinIO 适配器 | [MinioObjectStorage.java](../../src/main/java/com/jaxon/smart_gym/common/storage/minio/MinioObjectStorage.java) |
| E43 | MinIO 条件装配与配置校验 | [MinioStorageConfiguration.java](../../src/main/java/com/jaxon/smart_gym/common/storage/minio/MinioStorageConfiguration.java) |
| E44 | MinIO 配置属性 | [MinioStorageProperties.java](../../src/main/java/com/jaxon/smart_gym/common/storage/minio/MinioStorageProperties.java) |
| E45 | 图片真实内容校验 | [ImageUploadValidator.java](../../src/main/java/com/jaxon/smart_gym/media/internal/ImageUploadValidator.java) |
| E46 | 上传、绑定、补偿与清理 | [MediaAssetService.java](../../src/main/java/com/jaxon/smart_gym/media/internal/MediaAssetService.java) |
| E47 | 媒体独立调度线程池 | [MediaConfiguration.java](../../src/main/java/com/jaxon/smart_gym/media/internal/MediaConfiguration.java) |
| E48 | 运行配置 | [application.yml](../../src/main/resources/application.yml) |
| E49 | 媒体资源表与状态 | [V34__equipment_cover_media.sql](../../src/main/resources/db/migration/V34__equipment_cover_media.sql) |
| E50 | 训练计划确认唯一约束 | [V19__unique_workout_plan_confirmed_run.sql](../../src/main/resources/db/migration/V19__unique_workout_plan_confirmed_run.sql) |
| E51 | 提交幂等与消息序号迁移 | [V22__agent_message_submission_idempotency.sql](../../src/main/resources/db/migration/V22__agent_message_submission_idempotency.sql) |
| E52 | 后台任务表与索引 | [V23__agent_run_task.sql](../../src/main/resources/db/migration/V23__agent_run_task.sql) |
| E53 | HTTP TraceId 过滤器 | [TraceIdFilter.java](../../src/main/java/com/jaxon/smart_gym/common/trace/TraceIdFilter.java) |
| E54 | 任务可靠性集成测试 | [AgentTaskReliabilityIntegrationTests.java](../../src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskReliabilityIntegrationTests.java) |
| E55 | 确认流程集成测试 | [AgentConfirmationIntegrationTests.java](../../src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIntegrationTests.java) |
| E56 | 媒体绑定与清理集成测试 | [EquipmentMediaIntegrationTests.java](../../src/test/java/com/jaxon/smart_gym/media/internal/EquipmentMediaIntegrationTests.java) |
| E57 | MinIO 适配器测试 | [MinioObjectStorageTests.java](../../src/test/java/com/jaxon/smart_gym/common/storage/MinioObjectStorageTests.java) |
| E58 | MinIO 部署与历史验收说明 | [minio-storage-setup.md](../../docs/minio-storage-setup.md) |
| E59 | 确认 HTTP 入口 | [AgentConfirmationController.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/controller/AgentConfirmationController.java) |
| E60 | 历史消息序号分配与归属 | [AgentMessageService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentMessageService.java) |
| E61 | 模型异常转换 | [AgentModelErrors.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/gateway/AgentModelErrors.java) |
| E62 | Run 状态枚举 | [AgentRunStatus.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/domain/AgentRunStatus.java) |
| E63 | 原始确认请求规范化 | [ConfirmationRequestFingerprint.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/service/ConfirmationRequestFingerprint.java) |
| E64 | 近期训练只读查询 | [RecentWorkoutQueryService.java](../../src/main/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutQueryService.java) |

## 附录 B：官方概念参考

核对日期：2026-12-01。下面补充通用框架与协议概念；项目是否启用某项能力仍以附录 A 源码为准。AWS S3 文档用于解释签名访问语义，不代表本项目使用 AWS 托管存储。以下地址以代码形式保留，方便复制查阅。

- **D1 — Spring Security：JWT Resource Server**。令牌验证流程、Authentication 和权限转换。`https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html`
- **D2 — Spring AI：Tool Calling**。工具注册、调用以及工具上下文的职责。`https://docs.spring.io/spring-ai/reference/api/tools.html`
- **D3 — Spring Security：CSRF**。浏览器凭据附带方式与无会话应用的 CSRF 判断。`https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html`
- **D4 — Spring Framework：声明式事务注解**。代理方式和事务边界。`https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html`
- **D5 — Spring Security：Password Storage**。PasswordEncoder、DelegatingPasswordEncoder 与密码哈希。`https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html`
- **D6 — MinIO Java SDK API**。MinioClient、S3 操作与签名。`https://minio-java.min.io/io/minio/MinioClient.html`
- **D7 — Amazon S3：Presigned URLs**。临时访问授权、有效期和凭据关系。`https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html`
- **D8 — Amazon S3：Object / ETag**。ETag 与内容 MD5 的关系及分片上传例外。`https://docs.aws.amazon.com/AmazonS3/latest/API/API_Object.html`

## 附录 C：复习顺序

1. 先练 Q01、Q04，形成一分钟项目介绍和一个可讲透的难点。
2. Agent 主线：Q06 → Q08 → Q09 → Q11～Q16 → Q26～Q29。画出提交、执行、确认三段边界。
3. Security 主线：Q35～Q43 → Q45～Q49。重点分清退出、禁用、撤权与自然过期。
4. MinIO 主线：Q57～Q67。用“上传成功但绑定失败”“清理时并发绑定”解释设计价值。
5. 用 Q73～Q80 做模拟面试，检查能否把三个模块联系起来。


<!-- 源码证据链接定义 -->
[E01]: ../../pom.xml
[E02]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/controller/AgentController.java
[E03]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentStreamService.java
[E04]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunOrchestrator.java
[E05]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentRunTransactionService.java
[E06]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentMessageRequestFingerprint.java
[E07]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskService.java
[E08]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/mapper/AgentRunTaskMapper.java
[E09]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskDispatcher.java
[E10]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskRunner.java
[E11]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentExecutionGuard.java
[E12]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/config/AgentAsyncConfig.java
[E13]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentHistoryWindowPolicy.java
[E14]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConversationHistoryLoader.java
[E15]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentIntentClassifier.java
[E16]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/gateway/SpringAiAgentQaModelGateway.java
[E17]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/config/AgentQaToolConfig.java
[E18]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/model/AgentToolExecutionContext.java
[E19]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutToolExecutor.java
[E20]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentToolCallService.java
[E21]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/gateway/SpringAiAgentModelGateway.java
[E22]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanDraftGenerator.java
[E23]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutPlanDraftValidator.java
[E24]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutExerciseCandidateLoader.java
[E25]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationService.java
[E26]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIdempotencyService.java
[E27]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutConfirmationRevalidator.java
[E28]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutCatalogLockService.java
[E29]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/WorkoutTaskStateStore.java
[E30]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/KnowledgeRetriever.java
[E31]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/KnowledgeVectors.java
[E32]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/security/SecurityConfig.java
[E33]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/security/JwtConfig.java
[E34]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/security/JwtTokenService.java
[E35]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/service/AuthService.java
[E36]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/service/RefreshTokenService.java
[E37]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/security/AccountAccess.java
[E38]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/security/RestAuthenticationEntryPoint.java
[E39]: ../../src/main/java/com/jaxon/smart_gym/identity/internal/security/RestAccessDeniedHandler.java
[E40]: ../../src/main/java/com/jaxon/smart_gym/admin/internal/repository/AdminStore.java
[E41]: ../../src/main/java/com/jaxon/smart_gym/common/storage/ObjectStorage.java
[E42]: ../../src/main/java/com/jaxon/smart_gym/common/storage/minio/MinioObjectStorage.java
[E43]: ../../src/main/java/com/jaxon/smart_gym/common/storage/minio/MinioStorageConfiguration.java
[E44]: ../../src/main/java/com/jaxon/smart_gym/common/storage/minio/MinioStorageProperties.java
[E45]: ../../src/main/java/com/jaxon/smart_gym/media/internal/ImageUploadValidator.java
[E46]: ../../src/main/java/com/jaxon/smart_gym/media/internal/MediaAssetService.java
[E47]: ../../src/main/java/com/jaxon/smart_gym/media/internal/MediaConfiguration.java
[E48]: ../../src/main/resources/application.yml
[E49]: ../../src/main/resources/db/migration/V34__equipment_cover_media.sql
[E50]: ../../src/main/resources/db/migration/V19__unique_workout_plan_confirmed_run.sql
[E51]: ../../src/main/resources/db/migration/V22__agent_message_submission_idempotency.sql
[E52]: ../../src/main/resources/db/migration/V23__agent_run_task.sql
[E53]: ../../src/main/java/com/jaxon/smart_gym/common/trace/TraceIdFilter.java
[E54]: ../../src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentTaskReliabilityIntegrationTests.java
[E55]: ../../src/test/java/com/jaxon/smart_gym/agent/internal/service/AgentConfirmationIntegrationTests.java
[E56]: ../../src/test/java/com/jaxon/smart_gym/media/internal/EquipmentMediaIntegrationTests.java
[E57]: ../../src/test/java/com/jaxon/smart_gym/common/storage/MinioObjectStorageTests.java
[E58]: ../../docs/minio-storage-setup.md
[E59]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/controller/AgentConfirmationController.java
[E60]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/AgentMessageService.java
[E61]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/gateway/AgentModelErrors.java
[E62]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/domain/AgentRunStatus.java
[E63]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/service/ConfirmationRequestFingerprint.java
[E64]: ../../src/main/java/com/jaxon/smart_gym/agent/internal/tool/RecentWorkoutQueryService.java
