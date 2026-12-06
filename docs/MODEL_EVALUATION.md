# 模型固定集评测

执行器为 `scripts/evaluate-model.mjs`，需要 Node.js 22 以上。业务服务仍是 Java，不依赖 Python 评测运行时。当前新增八条独立固定案例，不沿用历史路由数据的准确率。

## 默认只离线检查

```powershell
node scripts/evaluate-model.mjs
node --test scripts/evaluate-model.test.mjs
```

默认只读取固定集并生成执行计划，不访问服务、不读取根目录 `.env`、不调用付费模型，不生成虚构质量成绩。输出默认 `.runtime/evaluation/model-quality.json`，包含数据集版本与 SHA256。

## 真实执行入口

只有同时提供 `--execute --allow-paid` 和 `EVAL_ISOLATED=true` 才可能连接独立模型沙箱。还必须提供买家和管理员评测账号的密码环境变量。不要连接真实资金环境；执行器会检查模型开启、沙箱启用、交易模式为 SANDBOX，以及账号角色和店铺一致。

```powershell
# 仅示例，本轮未执行。账号和密码通过本地环境或密钥管理器注入。
$env:EVAL_ISOLATED='true'
$env:EVAL_BUYER_USER='buyer'
$env:EVAL_ADMIN_USER='admin'
# 设置 EVAL_BUYER_PASSWORD、EVAL_ADMIN_PASSWORD 后再运行。
node scripts/evaluate-model.mjs --execute --allow-paid --base http://127.0.0.1:8088 --budget-usd 1 --max-tokens 100000 --input-usd-per-million 1 --output-usd-per-million 3 --output .runtime/evaluation/real-quality.json
```

价格参数必须按实际供应商报价填写。工具逐案例统计供应商返回的对话 Token 与估算费用，遇到用量缺失立即停止后续案例；已经发起的请求不能撤回。该预算是案例间的停止阈值，不是供应商硬费用上限，单案例可超出剩余预算。Embedding 与精排调用不含在对话费用内，须在独立供应商项目配置硬限额；输出明确标记费用范围。

每个案例新建会话，服务端按正常 Agent、权限和工具流程执行；禁止直接调用模型接口绕过业务层。应使用独立无真实客户数据的环境，可重复建立种子数据。工具不会自动删除评测会话，便于追溯，数据清理由测试环境保留策略管理。

## 报告与判定

逐条保存：案例编号、问题、运行／会话 ID、终态、耗时、Prompt 版本、知识发布版本、模型名称、模型调用台账、工具结果状态、引用证据、答案、已知 Token、估算对话费用。

自动规则检查关键词、禁用文本、必需／禁止工具、引用编号范围、证据存在性和资金结果红线。规则通过不代表语义正确、引用忠实或真实模型质量合格。每条报告保留人工复核字段 `faithfulness`、`helpfulness`、`note` 和状态，初始均为 PENDING，不让模型自评冒充人工验收。

上线前应扩充经业务人员标注且分层冻结的商品、政策、身份、歧义、改口、提示注入、异常依赖与多轮案例；单独维护训练／调试集和盲测集。当前八条只能作为可运行基线，不能据此宣称生产准确率。
