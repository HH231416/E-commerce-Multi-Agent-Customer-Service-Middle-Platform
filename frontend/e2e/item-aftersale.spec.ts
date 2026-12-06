import { test, expect, type Page } from "@playwright/test";

// 独立容器验收夹具：EC10003 为三件、实付299元。不得连接生产环境运行。
const password = process.env.E2E_PASSWORD || "Browser-local-only-2026!";
async function login(page: Page, user: string) {
  await page.goto("/#/login");
  await page.getByLabel("账号", { exact: true }).fill(user);
  await page.getByLabel("密码", { exact: true }).fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).not.toHaveURL(/#\/login/);
}

test("订单项退款、退回换货与补发全流程", async ({ browser }) => {
  test.setTimeout(150000);
  const buyerContext = await browser.newContext({
      baseURL: process.env.E2E_BASE_URL || "http://127.0.0.1:15175",
    }),
    adminContext = await browser.newContext({
      baseURL: process.env.E2E_BASE_URL || "http://127.0.0.1:15175",
    });
  const buyer = await buyerContext.newPage(),
    admin = await adminContext.newPage();
  try {
    await login(buyer, "buyer");
    await login(admin, "admin");
    for (const [operation, option] of [
      ["PARTIAL_REFUND", "按订单项部分退款"],
      ["EXCHANGE", "退回换货"],
      ["REPLACEMENT", "补发商品"],
    ]) {
      await buyer.goto("/#/service");
      await buyer.getByRole("button", { name: "新建会话" }).click();
      await buyer
        .locator(".order-card")
        .filter({ hasText: "EC10003" })
        .getByRole("button", { name: "申请售后" })
        .click();
      await buyer.locator(".el-dialog .el-select").click();
      await buyer.getByRole("option", { name: option, exact: true }).click();
      await buyer.getByRole("spinbutton").fill("1");
      await buyer
        .getByPlaceholder("请说明售后原因")
        .fill(`浏览器验收 ${operation}`);
      await buyer.getByRole("button", { name: "核验并生成确认卡" }).click();
      await expect(
        buyer.getByText("请核对售后申请", { exact: true }),
      ).toBeVisible();
      if (operation === "PARTIAL_REFUND")
        await expect(buyer.locator(".confirmation-card")).toContainText(
          "¥99.66",
        );
      else
        await expect(buyer.locator(".confirmation-card")).toContainText(
          "¥0.00",
        );
      await buyer.getByRole("button", { name: "确认并提交申请" }).click();
      await expect(
        buyer.getByText("申请已提交，请在我的售后查看审核进度", {
          exact: true,
        }),
      ).toBeVisible();
      const rows = await (
        await buyerContext.request.get("/api/v1/aftersales")
      ).json();
      const current = rows.find(
        (c: { operation: string; status: string }) =>
          c.operation === operation && c.status === "UNDER_REVIEW",
      );
      expect(current).toBeTruthy();
      await admin.goto("/#/aftersales");
      await admin.getByRole("button", { name: "刷新列表" }).click();
      await admin
        .locator(".el-table__row")
        .filter({
          hasText: operation === "PARTIAL_REFUND" ? "按订单项退款" : option,
        })
        .getByRole("button", { name: "查看详情" })
        .click();
      await admin
        .getByPlaceholder("填写资格核验依据与处理说明")
        .fill(`已核验订单项、数量与 ${operation} 规则`);
      await admin
        .getByRole("button", { name: "审核通过", exact: true })
        .click();
      if (operation === "EXCHANGE") {
        await expect(
          admin.getByRole("button", { name: "确认已收件并核验" }),
        ).toBeVisible();
        await admin.getByRole("button", { name: "确认已收件并核验" }).click();
        await admin.getByRole("button", { name: "确定", exact: true }).click();
      }
      if (operation !== "PARTIAL_REFUND") {
        await expect(admin.getByPlaceholder("承运商")).toBeVisible();
        await admin.getByPlaceholder("承运商").fill("顺丰");
        await admin.getByPlaceholder("物流单号").fill(`SF-${operation}-10003`);
        await admin.getByRole("button", { name: "确认出库发货" }).click();
        await admin.getByRole("button", { name: "确定", exact: true }).click();
        await buyer.goto("/#/aftersales");
        await buyer.getByRole("button", { name: "刷新列表" }).click();
        await buyer
          .locator(".el-table__row")
          .filter({ hasText: option })
          .getByRole("button", { name: "查看详情" })
          .click();
        await expect(
          buyer.getByRole("button", { name: "确认收到换补商品" }),
        ).toBeVisible();
        await buyer.getByRole("button", { name: "确认收到换补商品" }).click();
        await buyer.getByRole("button", { name: "确定", exact: true }).click();
        await expect(
          buyer.locator(".el-drawer").getByText("已完成", { exact: true }),
        ).toBeVisible();
        await buyer.getByRole('dialog',{name:'售后申请详情'}).getByRole("button", { name: "关闭此对话框" }).click();
      }
      await expect
        .poll(async () => {
          const response = await buyerContext.request.get(
            `/api/v1/aftersales/${current.id}`,
          );
          return (await response.json()).status;
        })
        .toBe("COMPLETED");
      await admin.getByRole('dialog',{name:'售后申请详情'}).getByRole("button", { name: "关闭此对话框" }).click();
    }
    const order = await (
      await buyerContext.request.get("/api/v1/orders/EC10003")
    ).json();
    expect(order.refundedMinor).toBe(9966);
    expect(order.items[0].servicedQuantity).toBe(3);
    expect(order.items[0].reservedQuantity).toBe(0);
    await buyer.screenshot({
      path: "test-results/item-aftersale.png",
      fullPage: true,
    });
  } finally {
    await buyerContext.close();
    await adminContext.close();
  }
});
