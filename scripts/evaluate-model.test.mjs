import { test } from 'node:test';
import assert from 'node:assert/strict';
import { evaluate, checkCase } from './evaluate-model.mjs';
import { createServer } from 'node:http';
test('默认离线计划不访问任何服务',async()=>{const result=await evaluate({base:'http://127.0.0.1:1',output:'.runtime/evaluation/test-dry-run.json'});assert.equal(result.mode,'DRY_RUN');assert.equal(result.cases.length,0);assert.equal(result.plannedCases,8);});
test('未显式授权不能发起调用',async()=>{await assert.rejects(()=>evaluate({execute:true}),/allow-paid/);});
test('规则断言与人工评审分开且校验引用范围',()=>{const result=checkCase({requiredTools:['searchProducts'],requiresEvidence:true},{status:'COMPLETED',tools:[{toolName:'searchProducts',status:'SUCCEEDED'}]},'参考[S2]',{evidence:[{id:'c1'}]});assert.equal(result.checks.citationRange,false);assert.equal(result.rulePassed,false);assert.equal(result.humanReview.status,'PENDING');});
for(const known of [true,false])test(`本地协议服务验证执行与${known?'用量报告':'未知用量停止'}`,async()=>{
  let cookie=false;
  const server=createServer(async(req,res)=>{let body='';for await(const chunk of req)body+=chunk;const path=req.url;let data;
    if(path.endsWith('/health'))data={status:'UP',modelEnabled:true,sandbox:true,commerceMode:'SANDBOX'};
    else if(path.endsWith('/auth/csrf')){res.setHeader('Set-Cookie','SUPPORT_SESSION=local-test; HttpOnly');data={token:'csrf-local'};}
    else if(path.endsWith('/auth/login')){cookie ||= req.headers.cookie?.includes('SUPPORT_SESSION=local-test');const input=JSON.parse(body);assert.equal(req.headers['x-csrf-token'],'csrf-local');data={id:input.username,role:input.username==='admin'?'ADMIN':'CUSTOMER',tenantId:'t1',shopId:'s1'};}
    else if(path.endsWith('/agentops/runs/r1'))data={status:'COMPLETED',promptVersion:'p1',knowledgeRelease:'k1',models:[{modelName:'local-protocol-stub',inputTokens:known?10:null,outputTokens:known?5:null}],tools:[{toolName:'searchProducts',status:'SUCCEEDED'}]};
    else if(path.endsWith('/messages'))data={runId:'r1'};
    else if(path.endsWith('/conversations')&&req.method==='POST')data={id:'c1'};
    else if(path.endsWith('/conversations/c1'))data={runs:[{id:'r1',status:'COMPLETED'}],messages:[{content:'降噪耳机299元',metadata:{runId:'r1'}}]};
    else{res.statusCode=404;res.end();return;}res.setHeader('Content-Type','application/json');res.end(JSON.stringify(data));
  });
  await new Promise(r=>server.listen(0,'127.0.0.1',r));
  try{const report=await evaluate({execute:true,'allow-paid':true,base:`http://127.0.0.1:${server.address().port}`,limit:'1','budget-usd':'1','max-tokens':'100000','input-usd-per-million':'1','output-usd-per-million':'3',output:`.runtime/evaluation/protocol-${known}.json`},{EVAL_ISOLATED:'true',EVAL_BUYER_PASSWORD:'local-only',EVAL_ADMIN_PASSWORD:'local-only'});assert.equal(cookie,true);assert.equal(report.cases.length,1);assert.equal(report.cases[0].models[0].modelName,'local-protocol-stub');assert.equal(report.cases[0].humanReview.status,'PENDING');assert.equal(report.stoppedReason,known?undefined:'unknown_usage');assert.equal(report.cases[0].usage.tokens,known?15:null);}finally{await new Promise(r=>server.close(r));}
});
