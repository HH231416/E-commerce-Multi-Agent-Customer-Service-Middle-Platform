export interface Actor {
  id: string;
  tenantId: string;
  shopId: string;
  username: string;
  displayName: string;
  role: "CUSTOMER" | "SUPPORT" | "ADMIN";
}
export interface Health {
  status: string;
  version: string;
  sandbox: boolean;
  modelEnabled: boolean;
  knowledgeMode: string;
  commerceMode: string;
}
export interface Evidence {
  id: string;
  documentId: string;
  title: string;
  content: string;
  releaseId: string;
  score: number;
  method: string;
}
export interface Order {
  items?: OrderItem[];
  id: string;
  customerId: string;
  productName: string;
  status: string;
  paidMinor: number;
  refundedMinor: number;
  reservedMinor: number;
  currency: string;
  tracking: string;
  version: number;
}
export interface OrderItem {
  id: string;
  productId: string;
  quantity: number;
  paidMinor: number;
  refundedMinor: number;
  reservedMinor: number;
  servicedQuantity: number;
  reservedQuantity: number;
}
export interface Draft {
  id: string;
  orderId: string;
  operation: string;
  reason: string;
  amountMinor: number;
  currency: string;
  draftVersion: number;
  expiresAt: number;
  status: string;
}
export interface Message {
  id: string;
  role: "USER" | "ASSISTANT" | "STAFF" | "SYSTEM";
  content: string;
  createdAt: number;
  metadata: {
    evidence?: Evidence[];
    displayName?: string;
    draft?: Draft;
    runId?: string;
  };
}
export interface Run {
  id: string;
  status: string;
  intent: string;
  errorCode: string;
  createdAt: number;
  conversationId: string;
  modelCalls: number;
  promptVersion: string;
  knowledgeRelease: string;
  updatedAt: number;
}
export interface Conversation {
  id: string;
  title: string;
  mode: string;
  modeVersion: number;
  customerId: string;
  assignedTo: string | null;
  updatedAt: number;
}
export interface ConversationDetail extends Conversation {
  messages: Message[];
  drafts: Draft[];
  runs: Run[];
  attachments: {
    id: string;
    originalName: string;
    mediaType: string;
    sizeBytes: number;
  }[];
}
export interface Accepted {
  messageId: string;
  runId: string;
  status: string;
}
export interface RunEvent {
  runId: string;
  conversationId: string;
  modeVersion: number;
  sequence: number;
  type: string;
  payload: {
    content?: string;
    status?: string;
    detail?: string;
    code?: string;
  };
}
export interface Case {
  itemsJson?: string;
  deliveries?: {
    id: string;
    status: string;
    carrier?: string;
    trackingNo?: string;
  }[];
  id: string;
  orderId: string;
  operation: string;
  reason: string;
  amountMinor: number;
  status: string;
  createdAt: number;
  reviewNote?: string;
  commands?: Command[];
}
export interface Command {
  deliveryStatus?: string;
  attempts?: number;
  id: string;
  status: string;
  externalId: string;
  updatedAt: number;
}
export interface Handoff {
  id: string;
  conversationId: string;
  title: string;
  customerId: string;
  reason: string;
  priority: number;
  summary: string;
  createdAt: number;
}
export interface Staff {
  id: string;
  displayName: string;
  role: string;
  capacity: number;
  lastSeen: number;
}
export interface Ticket {
  id: string;
  conversationId: string;
  assignedTo: string;
  summary: string;
  category: string;
  status: string;
  dueAt: number;
  updatedAt: number;
  events?: {
    id: string;
    eventType: string;
    content: string;
    internalOnly: boolean;
    createdAt: number;
  }[];
}
export interface KnowledgeDocument {
  id: string;
  title: string;
  visibility: string;
  status: string;
  effectiveFrom: number;
  effectiveTo: number;
  createdAt: number;
}
export interface Release {
  id: string;
  status: string;
  indexName: string;
  createdAt: number;
}
export interface Releases {
  items: Release[];
  active: { releaseId?: string; version?: number };
  mode: string;
}
export interface Overview {
  conversations: number;
  tickets: number;
  aftersales: number;
  runs: number;
  waiting: number;
  overdue: number;
  unknownCommands: number;
  runStates: { status: string; total: number }[];
  modelUsage: {
    calls: number;
    knownInputTokens: number;
    knownOutputTokens: number;
    unknownUsageCalls: number;
  };
  connectors: Record<string, string>;
}

const labels: Record<string, string> = {
  AI_ACTIVE: "智能接待",
  WAITING_HUMAN: "等待人工",
  HUMAN_ACTIVE: "人工接待",
  CLOSED: "已关闭",
  PAID: "已付款待发货",
  SHIPPED: "运输中",
  DELIVERED: "已签收",
  CANCELLED: "已取消",
  REFUNDED: "已退款",
  QUEUED: "排队中",
  RUNNING: "处理中",
  COMPLETED: "已完成",
  FAILED: "处理失败",
  NEW: "待分配",
  ASSIGNED: "已分配",
  PROCESSING: "处理中",
  RESOLVED: "已解决",
  WAITING_CUSTOMER: "等待客户",
  WAITING_EXTERNAL: "等待外部处理",
  AWAITING_CONFIRMATION: "等待本人确认",
  UNDER_REVIEW: "等待商家审核",
  WAITING_RETURN: "等待退件核验",
  REJECTED: "已拒绝",
  CREATED: "待投递",
  SUCCEEDED: "执行完成",
  UNKNOWN: "结果不明，待对账",
  CANCEL: "未发货取消",
  RETURN_REFUND: "退货退款",
  PARTIAL_REFUND: "按订单项退款",
  EXCHANGE: "退回换货",
  REPLACEMENT: "补发商品",
  WAITING_SHIPMENT: "等待换补发货",
  WAITING_DELIVERY: "等待买家签收",
  DISPATCHING: "正在投递",
  PENDING: "待审核",
  APPROVED: "已审核",
  WITHDRAWN: "已撤回",
  READY: "可发布",
  BUILDING: "构建中",
  PUBLIC: "买家公开",
  INTERNAL: "仅内部",
  SUPPORT: "客服坐席",
  ADMIN: "服务主管",
  CUSTOMER: "买家",
};
export const label = (value: string) => labels[value] ?? value;
export const money = (minor: number) => `¥${(minor / 100).toFixed(2)}`;
export const date = (value: number) =>
  new Date(Number(value)).toLocaleString("zh-CN", {
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
  });
export const shortId = (value: string) =>
  value.length > 16 ? value.slice(0, 8) : value;
