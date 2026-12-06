import { ref } from "vue";

export interface MallSku {
  id: string;
  code: string;
  specifications: string;
  priceMinor: number;
  status: string;
  version: number;
  available: number;
  onHand: number;
  reserved: number;
}
export interface MallProduct {
  id: string;
  name: string;
  description: string;
  categoryId: string | null;
  categoryName: string | null;
  status: string;
  version: number;
  skus: MallSku[];
}
export interface MallAddress {
  id: string;
  recipient: string;
  phone: string;
  region: string;
  street: string;
}
export interface MallCart {
  id: string;
  skuId: string;
  quantity: number;
  name: string;
  specifications: string;
  priceMinor: number;
  available: number;
  skuStatus: string;
  productStatus: string;
}
export interface MallItem {
  id: string;
  skuId: string;
  productName: string;
  specifications: string;
  quantity: number;
  unitPriceMinor: number;
  paidMinor: number;
  discountMinor: number;
  shippingMinor: number;
}
export interface MallPayment {
  id: string;
  provider: string;
  status: string;
  amountMinor: number;
  currency: string;
  checkoutUrl: string | null;
  refundedMinor: number;
  error: string | null;
}
export interface MallOrder {
  id: string;
  status: string;
  paymentStatus: string;
  fulfillmentStatus: string;
  refundStatus: string;
  totalMinor: number;
  goodsMinor: number;
  discountMinor: number;
  shippingMinor: number;
  paidMinor: number;
  refundedMinor: number;
  createdAt: number;
  expiresAt: number;
  tracking: string;
  items: MallItem[];
  address?: MallAddress;
  payment?: MallPayment;
  shipment?: {
    carrier: string;
    trackingNo: string;
    status: string;
    events: {
      id: string;
      description: string;
      source: string;
      createdAt: number;
    }[];
  };
}
export interface MallQuote {
  id: string;
  goodsMinor: number;
  discountMinor: number;
  shippingMinor: number;
  totalMinor: number;
  expiresAt: number;
  address: MallAddress;
  items: MallItem[];
}
const labels: Record<string, string> = {
  PENDING_PAYMENT: "待付款",
  PAID: "已付款",
  SHIPPED: "已发货",
  DELIVERED: "已签收",
  CANCELLED: "已取消",
  REFUNDED: "已全额退款",
  UNPAID: "未付款",
  UNFULFILLED: "未发货",
  NONE: "无退款",
  PARTIAL: "部分退款",
  FULL: "全部退款",
  PROCESSING: "处理中",
  CREATED: "待提交",
  PENDING: "等待渠道结果",
  UNKNOWN: "结果待查询",
  CLOSED: "已关闭",
  REVIEW: "到账异常待核验",
  SUCCEEDED: "成功",
  FAILED: "失败",
  ON_SALE: "在售",
  OFF_SALE: "已下架",
  RESERVE: "下单占用",
  CONSUME: "出库扣减",
  RELEASE: "释放占用",
  ADJUST: "人工调整",
  INITIAL: "初始入库",
  REPLACEMENT: "换补出库",
  sandbox: "本地沙箱",
  http: "商户网关",
  disabled: "未配置",
  LATE_REFUNDED: "迟到到账已退款",
};
export const mallLabel = (value: string) => labels[value] ?? value;
export function useMallAction() {
  const busy = ref(false),
    error = ref("");
  async function run(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    try {
      await action();
    } catch (ex) {
      error.value = (ex as Error).message;
    } finally {
      busy.value = false;
    }
  }
  return { busy, error, run };
}
