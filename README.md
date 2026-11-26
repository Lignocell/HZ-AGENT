# HZ-AGENT

HZ-AGENT 是一套面向个人长期使用、本地优先部署的 AI 陪伴与智能交互系统。项目聚焦 **消费级单卡（Windows + RTX 4060 8GB VRAM）** 下的工程落地，重点解决低延迟流式对话、并发与事务一致性、长短期混合记忆、显存资源隔离及故障降级问题。

> 所有对话、记忆与推理数据默认仅保存在本地，所有对外端口均绑定 `127.0.0.1` 回环地址，不依赖云端模型 API。

---

## 系统架构

```mermaid
flowchart LR
    User["浏览器 (http://127.0.0.1:8080)"] -->|HTTP / SSE| App["Spring Boot 应用容器 (前后端一体)"]

    subgraph Docker["Docker Compose 本地网络"]
        App -->|JDBC / Flyway| MySQL["MySQL 8.4 (会话 / 消息 / 记忆真相源 / 异步任务表)"]
        App -->|gRPC :6334| Qdrant["Qdrant v1.15.5 (可重建语义向量索引)"]
        App -->|HTTP :11434| Embed["Ollama CPU 容器 (embeddinggemma, 768维)"]
    end

    App -->|HTTP host.docker.internal:11434| HostOllama["宿主机 GPU Ollama (qwen3.5:4b, 4096 ctx)"]
```

---

## 核心特性与工程设计

1. **稳定的多轮 SSE 流式对话与可靠取消**
   - 基于 Spring MVC `StreamingResponseBody` 实现结构化 SSE 事件流（`accepted` / `delta` / `done` / `cancelled` / `error`）。
   - 采用 `requestId` 幂等校验与 MySQL InnoDB 行锁保证会话消息序号（`sequence`）严格有序；长耗时模型调用与数据库短事务解耦，支持中途取消并立刻中断上游 HTTP 流与落盘状态，重启后自动收敛遗留 `generating` 记录。
2. **8GB 显存资源隔离与单飞门禁**
   - 通过 `ModelGenerationGate`（`Semaphore(1)`）统一管控前台对话与后台记忆抽取，避免单卡并发推理引发显存抖动与 OOM。
   - `ContextAssembler` 按上下文窗口与输出上限动态计算输入预算，优先保留系统规则、用户记忆和当前问题，从旧到新自动裁剪历史轮次。
   - 将 768 维 Embedding 推理独立部署于无 GPU 挂载的 CPU 容器，避免与主模型争抢显存或触发模型换载。
3. **MySQL + Qdrant 双存储混合记忆体系**
   - **精确画像优先**：`profile`（姓名/职业）与 `preference`（回复风格/偏好）直接由 MySQL 精确读取，不依赖向量相似度概率命中；生成列唯一约束确保同一键仅有一条 `active` 记录，同时保留历史版本审计。
   - **语义事件补充**：`event` 记忆经异步索引任务表（`memory_index_task`）同步至 Qdrant，结合版本号防乱序（自动跳过过期旧任务）与失败退避重试保证最终一致性。
   - **回查拦截与故障降级**：语义召回命中候选后必须回查 MySQL 核验 `status = 'active'` 与精确 `version`，确保软删除或已覆盖记忆 100% 立即拦截；当 Qdrant 或 Embedding 不可用时，聊天主流程自动降级为仅画像模式，不受阻塞。
   - **索引可随时重建**：权威数据全部落在 MySQL，调用 `POST /api/memories/reindex` 即可从 MySQL 全量重建 Qdrant 向量索引。

---

## 实测性能与评测数据

以下数据均在同一硬件环境下真实采集并留存原始样本（Windows + NVIDIA GeForce RTX 4060 8GB VRAM，主模型 `qwen3.5:4b` GPU `num_ctx=4096`，Embedding `embeddinggemma` Docker CPU，Qdrant `v1.15.5`）。

### 1. 延迟、吞吐与显存基准

冷启动 2 次（前置 `ollama stop` 卸载显存）；4 类热启动场景各连续测试 15 次，报告中位数及 `[min ~ max]` 范围；生成速度按 Ollama `eval_count / (eval_duration / 1e9)` 计算。

| 场景 | 样本数 | 后端首片段延迟 TTFT (范围) | 完整请求耗时 (范围) | 模型加载耗时 `load_duration` | 生成速度 tok/s (范围) |
|---|---:|---|---|---|---|
| 冷启动 (Cold Start) | 2 | **4755 ms** (3237 ~ 4755) | **5834 ms** (3709 ~ 5834) | **4258 ms** (2994 ~ 4258) | **67.3** (66.8 ~ 67.3) |
| A. 热启动 - 短历史普通对话 | 15 | **120 ms** (110 ~ 154) | **972 ms** (732 ~ 1288) | **6 ms** (6 ~ 7) | **67.4** (66.5 ~ 68.2) |
| B. 热启动 - 长历史触发裁剪 | 15 | **227 ms** (120 ~ 289) | **1340 ms** (1125 ~ 1426) | **6 ms** (5 ~ 7) | **66.8** (65.7 ~ 67.1) |
| C. 热启动 - 语义记忆召回 | 15 | **120 ms** (108 ~ 175) | **1261 ms** (931 ~ 1554) | **6 ms** (5 ~ 8) | **67.1** (66.2 ~ 67.4) |
| D. 热启动 - 后台抽取并发期间 | 15 | **122 ms** (109 ~ 262) | **1189 ms** (983 ~ 1435) | **6 ms** (6 ~ 7) | **67.2** (66.7 ~ 67.7) |

- **语义检索附加耗时**：CPU Query Embedding 中位数 **29 ms**（27 ~ 30 ms），Qdrant 检索中位数 **3 ms**（3 ~ 13 ms），合计约 **32 ms**。
- **中途取消清理耗时**：发取消信号至上游流中断、数据库落盘与门禁释放中位数 **26 ms**（23 ~ 30 ms）。
- **显存与容器内存**：`nvidia-smi` 500ms 持续采样（192 次）显示系统总显存峰值 **4840 MiB / 8188 MiB（59.1%）**，主模型驻留 3.1 GB（100% GPU）；三个基础容器内存合计约 **1.8 GB**（`ollama-embed` 979 MiB / `mysql` 494 MiB / `qdrant` 336 MiB），并发抽取压测全程 0 OOM。

### 2. 固定记忆评测集与相似度阈值对照实验

基于版本化中文评测集 [memory-eval-dataset.json](src/test/resources/eval/memory-eval-dataset.json)（24 条抽取正/负例 + 6 条种子事件 + 18 条检索查询）实测结果：

| 维度 | 指标 | 实测结果 |
|---|---|---|
| 记忆抽取 (`qwen3.5:4b`) | 正例抽取通过率 / 负例拦截率 | **11 / 12 (91.7%)** / **10 / 12 (83.3%)**（0 解析异常） |
| **语义检索（阈值 `0.35`）** | 有效查询 Recall@3 / 无关查询误召回率 | **9 / 10 (90.0%)** / **0 / 8 (0.0%)** |
| **对照组（无阈值 `0.0`）** | 有效查询 Recall@3 / 无关查询误召回率 | **10 / 10 (100.0%)** / **8 / 8 (100.0%)** |

> 阈值 `0.35` 将无关问题的误注入率由 **100% 降至 0%**，代价仅是 1 条跨地域隐晦提问（“南方”匹配“深圳”，相似度 `0.304`）未达到阈值，体现了小参数模型下“宁可少召回也不注入噪声”的取舍。

---

## 技术栈

- **后端**：Java 17、Spring Boot 4.1.1、Spring Data JDBC、Flyway、MySQL 8.4
- **前端**：Vue 3、TypeScript、Vite、`markdown-it`
- **模型与检索**：Ollama（宿主机 GPU `qwen3.5:4b` + Docker CPU `embeddinggemma`）、Qdrant v1.15.5（gRPC）
- **部署与测试**：Docker Compose 多阶段构建、JUnit 5 分层测试（单元测试 / 集成测试 / 记忆评测 / 性能压测）

---

## 快速启动

### 前置环境
- Windows 10/11 + NVIDIA GPU（建议 8GB 及以上显存）
- [Docker Desktop](https://www.docker.com/products/docker-desktop/)
- 宿主机已安装并启动 [Ollama](https://ollama.com/)

### 1. 准备宿主机主模型
```powershell
ollama pull qwen3.5:4b
```

### 2. 创建本地环境变量文件
复制模板并替换为自定义密码（`.env` 不会提交到版本库）：
```powershell
Copy-Item .env.example .env
```

### 3. 一键构建并启动全部服务
在项目目录执行：
```powershell
docker compose up -d --build
```
等待 `mysql` 与 `app` 状态均变为 `healthy`（可通过 `docker compose ps` 查看）。

### 4. 拉取 CPU Embedding 模型（首次启动执行一次）
```powershell
docker compose exec ollama-embed ollama pull embeddinggemma
```

### 5. 访问应用
浏览器直接打开 **`http://127.0.0.1:8080`** 即可使用完整的对话与记忆管理界面。

### 本地前后端分离开发模式（可选）
若需热重载调试，可仅用 Compose 启动基础依赖，前后端本机分别运行：
```powershell
# 仅启动数据库、Qdrant 与 CPU Embedding
docker compose up -d mysql qdrant ollama-embed

# 前端热重载（http://127.0.0.1:5173，自动代理 /api 到 8080）
cd frontend
npm ci
npm run dev
```
后端在 IDE 中启动 `HzAgentApplication`，并在运行配置中传入环境变量 `MYSQL_PASSWORD`。

---

## 自动化测试与评测复现

测试已通过 Maven Profile 分层隔离，日常纯单元测试不依赖 Docker 与真实模型：

```powershell
# 1. 纯单元测试（8 类 / 65 用例，无需 Docker，约 10 秒）
.\mvnw.cmd test

# 以下测试依赖 Docker 服务，先加载 .env 到当前 PowerShell 进程：
Get-Content .env | ForEach-Object {
    if ($_ -match '^\s*([^#=]+?)\s*=\s*(.*)\s*$') {
        [Environment]::SetEnvironmentVariable($matches[1].Trim(), $matches[2].Trim().Trim('"').Trim("'"), 'Process')
    }
}

# 2. 真库与向量集成测试（5 类 / 18 用例，使用独立测试 collection）
.\mvnw.cmd test -Pintegration

# 3. 固定记忆评测集与阈值对照实验（生成 target/eval/memory-eval-report.md）
.\mvnw.cmd test -Pall-tests -Dtest=MemoryEvaluationTest "-Dhz.eval=true"

# 4. 真实性能压测与显存采样（生成 target/eval/perf-benchmark-report.md 与 perf-samples.csv）
.\mvnw.cmd test -Pall-tests -Dtest=PerformanceBenchmarkTest "-Dhz.bench=true"
```

---

## 数据备份、恢复与向量重建

MySQL 是会话、消息与记忆的唯一权威数据源；Qdrant 为衍生语义索引，随时可重建。

```powershell
# 逻辑备份 MySQL（一致性快照，导出到当前目录 backup.sql）
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysqldump --single-transaction --routines --triggers -u"$MYSQL_USER" "$MYSQL_DATABASE"' > backup.sql

# 恢复 MySQL
Get-Content -Raw backup.sql | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" "$MYSQL_DATABASE"'

# 从 MySQL 一键重建 Qdrant 全部有效记忆向量索引
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/api/memories/reindex
```

---

## 已知限制与后续演进

1. **4B 本地模型抽取边界**：受限于 4B 参数规模，在部分复杂表述下会出现字段误归类（如将身份或健康信息写入固定画像键），或对极隐晦的语义冲突表现较生硬；由于已抽象 `TextGenerationClient` 接口，后续升级显存硬件后可直接切换 14B/32B 本地模型并重跑同一套评测集验证。
2. **单卡门禁竞争**：前台聊天与后台记忆抽取共享 `Semaphore(1)`，后台执行抽取的约 1 秒窗口内前台请求可能收到 `MODEL_BUSY`；后续可演进为前台优先等待队列。
3. **长期记忆扩展**：当前版本将结构化画像收窄为 4 个固定键 + 自由事件以保证小模型下的可控性；后续计划在更大模型基础上演进为开放式检索-合并（`ADD / UPDATE / DELETE / NOOP`）长期记忆流水线，并逐步探索语音交互（Whisper / GPT-SoVITS）与移动端安全访问。
