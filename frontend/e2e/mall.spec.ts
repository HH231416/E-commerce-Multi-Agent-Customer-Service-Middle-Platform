import { test, expect, type Page } from "@playwright/test";

// 仅运行于独立业务沙箱。商品与订单均由界面创建，不依赖 EC10003 等种子订单。
const password = process.env.E2E_PASSWORD || "Browser-local-only-2026!";
async function login(page: Page, user: string) {
  await page.goto("/#/login");
  await page.getByLabel("账号", { exact: true }).fill(user);
  await page.getByLabel("密码", { exact: true }).fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).not.toHaveURL(/#\/login/);
}

test("新建商品→购物车→下单→沙箱支付→发货签收→订单咨询→部分退款与换补", async ({
  browser,
}) => {
  test.setTimeout(180000);
  const baseURL = process.env.E2E_BASE_URL || "http://127.0.0.1:15175";
  const buyerContext = await browser.newContext({ baseURL }),
    adminContext = await browser.newContext({ baseURL });
  const buyer = await buyerContext.newPage(),
    admin = await adminContext.newPage();
  const name = `商城浏览器商品${Date.now()}`,
    code = `E2E-${Date.now()}`;
  try {
    await login(admin, "admin");
    await admin.getByRole("link", { name: "商品与库存", exact: true }).click();
    await admin
      .getByRole("button", { name: "发布新商品", exact: true })
      .click();
    await admin.getByLabel("商品名称", { exact: true }).fill(name);
    await admin
      .getByLabel("商品描述", { exact: true })
      .fill("通过Vue操作创建的商城商品，用于订单和客服售后联动验收");
    await admin.getByLabel("SKU编码1", { exact: true }).fill(code);
    await admin.getByLabel("规格1", { exact: true }).fill("白色 / 标准款");
    await admin
      .getByRole("spinbutton", { name: "单价1", exact: true })
      .fill("1001");
    await admin
      .getByRole("spinbutton", { name: "库存1", exact: true })
      .fill("10");
    await admin.getByRole("button", { name: "发布商品", exact: true }).click();
    await expect(
      admin.getByRole("heading", { name, exact: true }),
    ).toBeVisible();
    await login(buyer, "buyer");
    await buyer.getByRole("link", { name: "青禾商城", exact: true }).click();
    await buyer.getByLabel("搜索商品", { exact: true }).fill(name);
    await buyer
      .locator(".mall-product-card")
      .filter({ hasText: name })
      .getByRole("button", { name: "加入购物车", exact: true })
      .click();
    await expect(
      buyer.getByText("已加入购物车", { exact: true }),
    ).toBeVisible();
    await buyer
      .getByRole("link", { name: "购物车与结算", exact: true })
      .click();
    await buyer.getByRole("button", { name: "新增地址", exact: true }).click();
    await buyer.getByLabel("收件人", { exact: true }).fill("商城验收买家");
    await buyer.getByLabel("联系电话", { exact: true }).fill("13800138000");
    await buyer
      .getByLabel("省市区", { exact: true })
      .fill("浙江省杭州市西湖区");
    await buyer.getByLabel("详细地址", { exact: true }).fill("商城验收路1号");
    await buyer.getByRole("button", { name: "保存地址", exact: true }).click();
    await expect(buyer.getByRole("dialog")).not.toBeVisible();
    await buyer
      .getByRole("spinbutton", { name: `${name}数量`, exact: true })
      .fill("3");
    await buyer.getByRole("heading", { name: "商品清单", exact: true }).click();
    await expect(
      buyer.getByRole("button", { name: "核算订单", exact: true }),
    ).toBeEnabled();
    await buyer.getByRole("button", { name: "核算订单", exact: true }).click();
    await expect(
      buyer.getByRole("heading", { name: "请核对结算报价", exact: true }),
    ).toBeVisible();
    await buyer.getByRole("button", { name: "提交订单", exact: true }).click();
    await expect(
      buyer.getByRole("button", { name: "进入收银台", exact: true }),
    ).toBeVisible();
    const orderId = decodeURIComponent(
      new URL(buyer.url()).hash.split("order=")[1],
    );
    expect(orderId).toMatch(/^EC\d+$/);
    await buyer
      .getByRole("button", { name: "进入收银台", exact: true })
      .click();
    await expect(
      buyer.getByText("本地沙箱收银台（无真实扣款）", { exact: true }),
    ).toBeVisible();
    await buyer
      .getByRole("button", { name: "沙箱确认支付", exact: true })
      .click();
    await expect(
      buyer.getByText("已付款，等待仓库发货", { exact: false }),
    ).toBeVisible();
    await admin.goto(`/#/mall/orders?order=${orderId}`);
    await admin.getByLabel("承运商", { exact: true }).fill("本地测试物流");
    await admin.getByLabel("运单号", { exact: true }).fill(`TEST-${orderId}`);
    await admin
      .getByRole("button", { name: "确认出库发货", exact: true })
      .click();
    await expect(
      admin.getByRole("heading", { name: "包裹与物流", exact: true }),
    ).toBeVisible();
    await buyer.getByRole("button", { name: "刷新订单", exact: true }).click();
    await buyer.getByRole("button", { name: "确认收货", exact: true }).click();
    await buyer.getByRole("button", { name: "确定", exact: true }).click();
    await expect(
      buyer.getByText("买家本人确认收货", { exact: false }),
    ).toBeVisible();
    await buyer.getByRole("link", { name: "咨询此订单", exact: true }).click();
    await expect(
      buyer.getByPlaceholder("描述你的问题，查询具体订单时请附上订单号…"),
    ).toHaveValue(`请查询订单 ${orderId} 的状态`);
    await buyer.getByRole("button", { name: "新建会话", exact: true }).click();
    for (const [operation, option] of [
      ["PARTIAL_REFUND", "按订单项部分退款"],
      ["EXCHANGE", "退回换货"],
      ["REPLACEMENT", "补发商品"],
    ]) {
      await buyer
        .locator(".order-card")
        .filter({ hasText: orderId })
        .getByRole("button", { name: "申请售后", exact: true })
        .click();
      await buyer.locator(".el-dialog .el-select").click();
      await buyer.getByRole("option", { name: option, exact: true }).click();
      await buyer.getByRole("spinbutton").fill("1");
      await buyer
        .getByPlaceholder("请说明售后原因")
        .fill(`商城新订单 ${operation}`);
      await buyer
        .getByRole("button", { name: "核验并生成确认卡", exact: true })
        .click();
      await expect(buyer.locator(".confirmation-card")).toContainText(
        operation === "PARTIAL_REFUND" ? "¥10.01" : "¥0.00",
      );
      await buyer
        .getByRole("button", { name: "确认并提交申请", exact: true })
        .click();
      await expect(
        buyer.getByText("申请已提交，请在我的售后查看审核进度", {
          exact: true,
        }),
      ).toBeVisible();
      const cases = await (
        await buyerContext.request.get("/api/v1/aftersales")
      ).json();
      const current = cases.find(
        (c: { orderId: string; operation: string; status: string }) =>
          c.orderId === orderId &&
          c.operation === operation &&
          c.status === "UNDER_REVIEW",
      );
      expect(current).toBeTruthy();
      await admin.goto("/#/aftersales");
      await admin
        .getByRole("button", { name: "刷新列表", exact: true })
        .click();
      await admin
        .locator(".el-table__row")
        .filter({ hasText: orderId })
        .filter({
          hasText: operation === "PARTIAL_REFUND" ? "按订单项退款" : option,
        })
        .getByRole("button", { name: "查看详情", exact: true })
        .click();
      await admin
        .getByPlaceholder("填写资格核验依据与处理说明")
        .fill("核验新商城订单与原支付记录");
      await admin
        .getByRole("button", { name: "审核通过", exact: true })
        .click();
      if (operation === "EXCHANGE") {
        await admin
          .getByRole("button", { name: "确认已收件并核验", exact: true })
          .click();
        await admin.getByRole("button", { name: "确定", exact: true }).click();
      }
      if (operation !== "PARTIAL_REFUND") {
        await expect(admin.getByPlaceholder("承运商")).toBeVisible();
        await admin.getByPlaceholder("承运商").fill("测试换补物流");
        await admin
          .getByPlaceholder("物流单号")
          .fill(`REP-${operation}-${orderId}`);
        await admin
          .getByRole("button", { name: "确认出库发货", exact: true })
          .click();
        await admin.getByRole("button", { name: "确定", exact: true }).click();
        await buyer.goto("/#/aftersales");
        await buyer
          .getByRole("button", { name: "刷新列表", exact: true })
          .click();
        await buyer
          .locator(".el-table__row")
          .filter({ hasText: orderId })
          .filter({ hasText: option })
          .getByRole("button", { name: "查看详情", exact: true })
          .click();
        await buyer
          .getByRole("button", { name: "确认收到换补商品", exact: true })
          .click();
        await buyer.getByRole("button", { name: "确定", exact: true }).click();
        await expect(
          buyer.locator(".el-drawer").getByText("已完成", { exact: true }),
        ).toBeVisible();
        await buyer
          .getByRole("dialog", { name: "售后申请详情" })
          .getByRole("button", { name: "关闭此对话框" })
          .click();
      }
      await expect
        .poll(
          async () =>
            (
              await (
                await buyerContext.request.get(
                  `/api/v1/aftersales/${current.id}`,
                )
              ).json()
            ).status,
        )
        .toBe("COMPLETED");
      await admin
        .getByRole("dialog", { name: "售后申请详情" })
        .getByRole("button", { name: "关闭此对话框" })
        .click();
      await buyer.goto(`/#/service?order=${orderId}`);
    }
    const order = await (
      await buyerContext.request.get(`/api/v1/mall/orders/${orderId}`)
    ).json();
    expect(order.paidMinor).toBe(3003);
    expect(order.refundedMinor).toBe(1001);
    expect(order.items[0].servicedQuantity).toBe(3);
    await admin.goto("/#/mall/payments");
    await expect(
      admin.getByRole("heading", { name: "支付与退款台账", exact: true }),
    ).toBeVisible();
    await expect(
      admin.locator(".el-table__row:visible").filter({ hasText: orderId }),
    ).toContainText("¥10.01");
    await admin.screenshot({
      path: "test-results/mall-payments.png",
      fullPage: true,
    });
    await buyer.goto(`/#/mall/orders?order=${orderId}`);
    await buyer.screenshot({
      path: "test-results/mall-order.png",
      fullPage: true,
    });
  } finally {
    await buyerContext.close();
    await adminContext.close();
  }
});
