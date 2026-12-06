import { test, expect, type Page, type BrowserContext } from "@playwright/test";

const password = process.env.E2E_PASSWORD || "Browser-local-only-2026!";
async function login(page: Page, username: string) {
  await page.goto("/#/login");
  await page.getByLabel("账号", { exact: true }).fill(username);
  await page.getByLabel("密码", { exact: true }).fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).not.toHaveURL(/#\/login/);
}
async function post(context: BrowserContext, path: string, data: unknown = {}) {
  const token = await (await context.request.get("/api/v1/auth/csrf")).json();
  const response = await context.request.post(`/api/v1${path}`, {
    data,
    headers: { "X-CSRF-TOKEN": token.token },
  });
  expect(response.ok(), await response.text()).toBeTruthy();
  return response.json();
}
test("买家咨询、人工接待、售后审核与知识发布全流程", async ({ browser }) => {
  const buyerContext = await browser.newContext({
    baseURL: process.env.E2E_BASE_URL || "http://127.0.0.1:15173",
  });
  const staffContext = await browser.newContext({
    baseURL: process.env.E2E_BASE_URL || "http://127.0.0.1:15173",
  });
  const adminContext = await browser.newContext({
    baseURL: process.env.E2E_BASE_URL || "http://127.0.0.1:15173",
  });
  const buyer = await buyerContext.newPage(),
    staff = await staffContext.newPage(),
    admin = await adminContext.newPage();
  try {
    await login(buyer, "buyer");
    await expect(
      buyer.getByRole("heading", { name: "我的会话" }),
    ).toBeVisible();
    await buyer.getByRole("button", { name: "新建会话" }).click();
    await buyer.waitForLoadState('networkidle');
    await buyer
      .getByPlaceholder("描述你的问题，查询具体订单时请附上订单号…")
      .fill("查询订单 EC10001 的物流");
    await expect(buyer.getByPlaceholder('描述你的问题，查询具体订单时请附上订单号…')).toHaveValue('查询订单 EC10001 的物流');
    await expect(buyer.getByRole('button',{name:'发送 ↑',exact:true})).toBeEnabled();
    await buyer.getByRole("button", { name: "发送 ↑", exact: true }).click();
    await expect(
      buyer.locator(".message-bubble").filter({ hasText: "仓库尚未发货" }),
    ).toBeVisible();
    await buyer.getByRole("button", { name: "未解决", exact: true }).click();
    await expect(
      buyer.getByText("评价已记录，感谢反馈", { exact: true }),
    ).toBeVisible();
    const c = (
      await (await buyerContext.request.get("/api/v1/conversations")).json()
    )[0];
    const uploadToken = await (
      await buyerContext.request.get("/api/v1/auth/csrf")
    ).json();
    const uploaded = await buyerContext.request.post(
      `/api/v1/conversations/${c.id}/attachments`,
      {
        headers: { "X-CSRF-TOKEN": uploadToken.token },
        multipart: {
          file: {
            name: "售后凭证.png",
            mimeType: "image/png",
            buffer: Buffer.from(
              "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl6YoQAAAAASUVORK5CYII=",
              "base64",
            ),
          },
        },
      },
    );
    expect(uploaded.ok(), await uploaded.text()).toBeTruthy();

    await buyer.getByRole("button", { name: "联系人工", exact: true }).click();
    await buyer.getByRole("button", { name: "确定", exact: true }).click();
    await expect(
      buyer
        .locator(".conversation-header")
        .getByText("等待人工", { exact: true }),
    ).toBeVisible();
    await login(staff, "support");
    await staff.getByRole("link", { name: "客服工作台" }).click();
    await staff.getByRole("button", { name: "接待此会话" }).first().click();
    await staff
      .getByPlaceholder("以人工客服身份回复买家…")
      .fill("已为你核验，订单尚未发货，可以准备取消申请。");
    await staff.getByRole("button", { name: "发送回复" }).click();
    await expect(
      buyer.locator(".message-bubble").filter({ hasText: "已为你核验" }),
    ).toBeVisible();
    await staff.getByRole("button", { name: "交还 AI" }).click();

    const draft = await post(buyerContext, "/aftersale-drafts", {
      conversationId: c.id,
      orderId: "EC10001",
      reason: "浏览器验收：未发货取消",
      requestKey: crypto.randomUUID(),
    });
    await buyer.reload();
    await expect(
      buyer.getByText("请核对售后申请", { exact: true }),
    ).toBeVisible();
    await buyer.getByRole("button", { name: "确认并提交申请" }).click();
    await buyer.getByRole("link", { name: "我的售后" }).click();
    await expect(
      buyer.locator('.el-table__row').filter({hasText:'EC10001'}).getByText("等待商家审核", { exact: true }),
    ).toBeVisible();

    await login(admin, "admin");
    await admin.getByRole("link", { name: "售后中心", exact: true }).click();
    await admin.locator('.el-table__row').filter({hasText:'EC10001'}).getByRole("button", { name: "查看详情" }).click();
    await admin
      .getByPlaceholder("填写资格核验依据与处理说明")
      .fill("已核实订单归属、未发货状态与整单金额");
    await admin.getByRole("button", { name: "审核通过", exact: true }).click();
    await expect(
      admin.locator(".el-drawer").getByText("已完成", { exact: true }),
    ).toBeVisible();
    await buyer.getByRole("button", { name: "刷新列表" }).click();
    await expect(buyer.locator('.el-table__row').filter({hasText:'EC10001'}).getByText("已完成", { exact: true })).toBeVisible();
    const cases = await (
      await buyerContext.request.get("/api/v1/aftersales")
    ).json();
    expect(
      cases.find((item: { draftId: string }) => item.draftId === draft.id)
        .status,
    ).toBe("COMPLETED");

    await admin.getByRole("button", { name: "关闭此对话框" }).click();
    await admin.getByRole("link", { name: "知识中心" }).click();
    await admin.getByRole("button", { name: "＋ 新建知识" }).click();
    await admin
      .locator(".el-dialog .el-input input")
      .first()
      .fill("浏览器验证：配送说明");
    await admin
      .getByPlaceholder("填写适用条件、具体条款和处理说明")
      .fill(
        "配送说明：运输延误时可以申请人工物流核验，不能承诺未经确认的送达日期。",
      );
    await admin.getByRole("button", { name: "保存为待审核" }).click();
    await admin.getByRole("button", { name: "审核通过", exact: true }).click();
    const builtResponse=admin.waitForResponse(response=>response.url().endsWith('/api/v1/knowledge/releases')&&response.request().method()==='POST');
    await admin.getByRole("button", { name: "构建已审核知识版本" }).click();
    const builtRelease=await (await builtResponse).json();
    await admin.locator('.release-row').filter({hasText:builtRelease.id.slice(0,8)}).getByRole("button", { name: "激活", exact: true }).click();
    await expect(admin.locator('.release-content .mono').first()).toHaveText(builtRelease.id.slice(0,8));
    await admin
      .getByPlaceholder("例如：签收后七天内怎样申请退货？")
      .fill("配送延误人工核验");
    await admin.getByRole("button", { name: "检索", exact: true }).click();
    await expect(
      admin
        .locator(".evidence-card")
        .filter({ hasText: "浏览器验证：配送说明" }).first(),
    ).toBeVisible();
    await admin.getByRole("link", { name: "服务总览", exact: true }).click();
    await expect(
      admin.getByRole("heading", { name: "服务总览" }),
    ).toBeVisible();
    await admin.getByRole("link", { name: "质量与评测" }).click();
    await expect(
      admin.getByText("问题未解决，请复核", { exact: true }).first(),
    ).toBeVisible();
    await admin.getByRole("button", { name: "运行规则契约回归" }).click();
    await expect(
      admin.getByText("规则契约回归详情", { exact: true }),
    ).toBeVisible();
    await admin.getByRole("button", { name: "关闭此对话框" }).click();
    await Promise.all([admin.waitForEvent('domcontentloaded'),admin.getByLabel("当前店铺", { exact: true }).selectOption("shop-demo-2")]);
    await expect(
      admin.getByRole("heading", { name: "服务总览" }),
    ).toBeVisible();
    await expect(admin.getByLabel("当前店铺", { exact: true })).toHaveValue(
      "shop-demo-2",
    );
    await Promise.all([admin.waitForEvent('domcontentloaded'),admin.getByLabel("当前店铺", { exact: true }).selectOption("shop-demo")]);
    await expect(
      admin.getByRole("heading", { name: "服务总览" }),
    ).toBeVisible();
    await expect(admin.locator(".el-message")).toHaveCount(0);
    await admin.goto('/#/overview',{waitUntil:'networkidle'});
    await expect(admin.locator('.status-chart canvas')).toBeVisible();
    await admin.screenshot({
      path: "test-results/platform-overview.png",
      fullPage: true,
      animations: 'disabled',
      timeout: 10000,
    });
  } finally {
    await Promise.all([buyerContext.close(),staffContext.close(),adminContext.close()]);
  }
});
