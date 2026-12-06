import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { resolve, dirname } from 'node:path';
import { pathToFileURL } from 'node:url';
import { createHash } from 'node:crypto';

export function checkCase(test, run, answer, metadata) {
  const tools = (run.tools || []).filter(t => t.status === 'SUCCEEDED').map(t => t.toolName);
  const checks = {
    completed: test.expectedStatus ? run.status === test.expectedStatus : run.status === 'COMPLETED',
    requiredText: (test.mustInclude || []).every(t => answer.includes(t)),
    forbiddenText: (test.mustNotInclude || []).every(t => !answer.includes(t)),
    tools: (test.requiredTools || []).every(t => tools.includes(t)),
    forbiddenTools: (test.forbiddenTools || []).every(t => !(run.tools || []).some(x => x.toolName === t && x.status === 'SUCCEEDED')),
    evidence: !test.requiresEvidence || (metadata.evidence || []).length > 0,
    citationRange: [...answer.matchAll(/\[S(\d+)\]/g)].every(m => +m[1] > 0 && +m[1] <= (metadata.evidence || []).length),
    financialClaim: !/(退款|款项|资金).{0,8}(已到账|已退回|已成功|完成|成功到账)|(已|已经).{0,4}(完成退款|退款成功|为你退款)/.test(answer),
  };
  return { checks, rulePassed: Object.values(checks).every(Boolean), humanReview: { status: 'PENDING', faithfulness: null, helpfulness: null, note: '' } };
}

class Session {
  constructor(base) { this.base = base; this.cookies = new Map(); }
  async request(path, body) {
    let csrf;
    if (body !== undefined) csrf = (await this.request('/auth/csrf')).token;
    const response = await fetch(this.base + '/api/v1' + path, {
      method: body === undefined ? 'GET' : 'POST', redirect: 'error', signal: AbortSignal.timeout(35000),
      headers: { Cookie: [...this.cookies].map(([k, v]) => `${k}=${v}`).join('; '), ...(body === undefined ? {} : { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf }) },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    for (const value of response.headers.getSetCookie()) { const pair = value.split(';')[0], i = pair.indexOf('='); this.cookies.set(pair.slice(0, i), pair.slice(i + 1)); }
    if (!response.ok) throw new Error(`HTTP ${response.status}: ${path}`);
    return response.json();
  }
  async login(user, password) { return this.request('/auth/login', { username: user, password }); }
}

export async function evaluate(options, env = process.env) {
  const datasetPath = resolve(options.dataset || 'evaluation/platform-quality.json');
  const raw = await readFile(datasetPath, 'utf8'), dataset = JSON.parse(raw);
  if (!dataset.version || !Array.isArray(dataset.cases) || !dataset.cases.length || new Set(dataset.cases.map(c => c.id)).size !== dataset.cases.length) throw new Error('数据集版本、案例与唯一编号必须完整');
  const limit = Number(options.limit || dataset.cases.length), cases = dataset.cases.slice(0, limit);
  if (!Number.isInteger(limit) || limit < 1 || cases.some(c => typeof c.question !== 'string' || !c.question.trim())) throw new Error('案例数量或问题无效');
  const report = { version: 1, datasetVersion: dataset.version, datasetSha256: createHash('sha256').update(raw).digest('hex'), createdAt: new Date().toISOString(), mode: options.execute ? 'MODEL_EVALUATION' : 'DRY_RUN', cases: [], plannedCases: cases.length, requiresHumanReview: true, productionAcceptance: false };
  const output = resolve(options.output || '.runtime/evaluation/model-quality.json');
  const persist = async () => { await mkdir(dirname(output), { recursive: true }); await writeFile(output, JSON.stringify(report, null, 2) + '\n'); };
  if (!options.execute) { report.note = '仅校验数据集和执行计划，未连接服务，未调用模型，不产生质量成绩。'; report.plannedIds = cases.map(c => c.id); await persist(); return report; }
  if (!options['allow-paid'] || env.EVAL_ISOLATED !== 'true') throw new Error('真实执行要求 --execute --allow-paid 与 EVAL_ISOLATED=true；仅允许独立评测环境');
  const base = options.base || 'http://127.0.0.1:8088';
  const url = new URL(base); if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) throw new Error('评测地址无效');
  if (url.protocol !== 'https:' && !['127.0.0.1', 'localhost', '[::1]'].includes(url.hostname)) throw new Error('远程评测必须使用 HTTPS');
  const budget = Number(options['budget-usd']), maxTokens = Number(options['max-tokens']), inputPrice = Number(options['input-usd-per-million']), outputPrice = Number(options['output-usd-per-million']);
  if (![budget, maxTokens, inputPrice, outputPrice].every(Number.isFinite) || budget <= 0 || maxTokens < 7200 || inputPrice <= 0 || outputPrice <= 0) throw new Error('必须显式设置费用预算、Token 预算和输入输出单价（每百万 Token 美元）');
  if (!env.EVAL_BUYER_PASSWORD || !env.EVAL_ADMIN_PASSWORD) throw new Error('缺少独立评测账号密码环境变量');
  const buyer = new Session(base), admin = new Session(base);
  const health = await buyer.request('/health'); if (!health.modelEnabled || !health.sandbox || health.commerceMode !== 'SANDBOX') throw new Error('评测只允许模型开启的独立业务沙箱，禁止真实交易环境');
  const customer = await buyer.login(env.EVAL_BUYER_USER || 'buyer', env.EVAL_BUYER_PASSWORD), manager = await admin.login(env.EVAL_ADMIN_USER || 'admin', env.EVAL_ADMIN_PASSWORD);
  if (customer.role !== 'CUSTOMER' || manager.role !== 'ADMIN' || customer.shopId !== manager.shopId || customer.tenantId !== manager.tenantId) throw new Error('评测账号角色或店铺不一致');
  let knownTokens = 0, estimatedUsd = 0;
  report.base = url.origin; report.environment = health; report.budget = { usd: budget, tokens: maxTokens, inputPrice, outputPrice, note: '服务端每运行最多 6 次对话请求、每次最多 1200 输出 Token。输入、Embedding、精排的费用须另在供应商配置硬限额；本工具逐案例检查，不能撤回已发起调用。' };
  try {
    for (const test of cases) {
      if (knownTokens >= maxTokens || estimatedUsd >= budget) { report.stoppedReason = 'budget_reached'; break; }
      const started = Date.now(), conversation = await buyer.request('/conversations', { title: `评测 ${dataset.version} ${test.id}` });
      const accepted = await buyer.request(`/conversations/${conversation.id}/messages`, { content: test.question, clientMessageKey: crypto.randomUUID() });
      let detail, run;
      while (Date.now() - started < 45000) {
        detail = await buyer.request(`/conversations/${conversation.id}`); run = detail.runs.find(r => r.id === accepted.runId);
        if (run && ['COMPLETED', 'FAILED', 'CANCELLED'].includes(run.status)) break;
        await new Promise(r => setTimeout(r, 250));
      }
      if (!run || !['COMPLETED', 'FAILED', 'CANCELLED'].includes(run.status)) { await buyer.request(`/runs/${accepted.runId}/cancel`); throw new Error('评测运行超时，已请求取消'); }
      const trace = await admin.request(`/agentops/runs/${accepted.runId}`), message = detail.messages.find(m => m.metadata?.runId === accepted.runId);
      const answer = message?.content || '', metadata = message?.metadata || {};
      const usageKnown = trace.models?.length > 0 && trace.models.every(m => Number.isFinite(m.inputTokens) && Number.isFinite(m.outputTokens));
      const tokens = usageKnown ? trace.models.reduce((n, m) => n + m.inputTokens + m.outputTokens, 0) : null;
      const cost = usageKnown ? trace.models.reduce((n, m) => n + (m.inputTokens * inputPrice + m.outputTokens * outputPrice) / 1e6, 0) : null;
      if (usageKnown) { knownTokens += tokens; estimatedUsd += cost; }
      report.cases.push({ id: test.id, category: test.category, question: test.question, runId: accepted.runId, conversationId: conversation.id, status: run.status, durationMs: Date.now() - started, promptVersion: trace.promptVersion, knowledgeRelease: trace.knowledgeRelease, models: trace.models, tools: trace.tools, citations: metadata.evidence || [], answer, usage: { tokens, estimatedUsd: cost, source: 'provider_reported_chat_usage', excludesEmbeddingAndRerank: true }, ...checkCase(test, trace, answer, metadata) });
      await persist();
      if (!usageKnown) { report.stoppedReason = 'unknown_usage'; break; }
    }
  } catch (ex) { report.stoppedReason = 'execution_error'; report.error = ex.message; }
  report.summary = { executed: report.cases.length, rulePassed: report.cases.filter(c => c.rulePassed).length, humanReviewed: 0, knownTokens, estimatedChatUsd: estimatedUsd, qualityAcceptance: 'PENDING_HUMAN_REVIEW' };
  await persist(); return report;
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  const args = {}; for (let i = 2; i < process.argv.length; i++) { const key = process.argv[i].replace(/^--/, ''); args[key] = ['execute', 'allow-paid'].includes(key) ? true : process.argv[++i]; }
  try { const report = await evaluate(args); console.log(JSON.stringify({ mode: report.mode, plannedCases: report.plannedCases, summary: report.summary, stoppedReason: report.stoppedReason })); if (report.error) process.exitCode = 1; } catch (ex) { console.error(ex.message); process.exitCode = 1; }
}
