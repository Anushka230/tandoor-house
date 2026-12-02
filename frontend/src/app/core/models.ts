/** Response shapes of the Spring Boot API (see docs/API.md). */
export interface Meta {
  business: string; timezone: string; today: string; firstOrderDate: string | null; lastOrderDate: string | null; empty: boolean;
  rows: Record<string, number>; ordersByStatus: Record<string, number>; version: number;
  lastImport: { id: number; fileName: string; status: string; finishedAt: string } | null;
}
export interface Kpis {
  orders: number; netSales: number; grossSales: number; itemsSold: number; discounts: number; coupons: number; tax: number; serviceCharge: number; billedTotal: number;
  tips: number; orderGratuity: number; totalPayments: number; cash: number; card: number; other: number; operatingDays: number; avgOrderValue: number; cancelledOrders: number; openOrders: number;
}
export interface TrendPoint { period: string; orders: number; netSales: number; grossSales: number; avgOrderValue: number; tax: number; discounts: number; tips: number; totalPayments: number; items: number; days: number }
export interface TypeRow { orderType: string; orders: number; netSales: number; billedTotal: number; avgOrderValue: number }
export interface TopItem { itemGid: number; name: string; qty: number; revenue: number }
export interface Summary {
  range: { from: string; to: string; all: boolean }; kpis: Kpis; previous: Kpis | null; previousRange: { from: string; to: string } | null;
  byType: TypeRow[]; methods: { method: string; amount: number }[]; topItems: TopItem[]; trend: TrendPoint[]; granularity: string;
}
export interface WeekdayRow { dow: number; orders: number; netSales: number; days: number; netPerDay: number; ordersPerDay: number }
export interface HourRow { hour: number; orders: number; netSales: number; avgOrderValue: number }
export interface Breakdown {
  granularity: string; byType: TypeRow[]; byWeekday: WeekdayRow[]; byHour: HourRow[];
  discounts: { totalDiscounts: number; discountedOrders: number; avgDiscount: number; coupons: number; couponOrders: number; grossSales: number; series: { period: string; discounts: number; coupons: number; discountedOrders: number }[] };
  tax: { totalTax: number; netSales: number; serviceCharge: number; byRate: { rate: number; orders: number; tax: number }[]; series: { period: string; tax: number }[] };
  gratuity: { tipsFromPayments: number; ordersWithTip: number; avgTip: number; orderGratuityField: number; netSales: number; firstTipDate: string | null; series: { period: string; tips: number }[] };
}
export interface OrderRow {
  gid: number; orderNo: string; orderTs: string; orderType: string; status: string; total: number; netSales: number; tax: number; tips: number; discount: number; items: number; guests: number | null;
  paymentType: string | null; cardType: string | null; customer: string | null; customerId: string | null;
}
export interface Page<T> { items: T[]; total: number; page: number; size: number }
export interface OrderDetail extends OrderRow {
  info: { orderTypeRaw: string; tableNo: string | null; guests: number | null; serverGid: number | null; headerPaymentType: string | null; discountPercent: number; discountAmount: number; gratuityAmount: number; taxPercent: number | null;
    tenderAmount: number; changeAmount: number; deliveryCharge: number; voidReason: string | null; orderFrom: string | null; inHistoryTable: boolean; source: string; paidTs: string | null };
  lines: { gid: number; itemGid: number; name: string; itemCode: string | null; qty: number; unitPrice: number; amount: number; status: string; voidReason: string | null; comments: string | null; seatNo: number | null }[];
  bills: { gid: number; billNo: number | null; billAmount: number; tax: number; coupon: number; serviceCharge: number; total: number;
    payments: { gid: number; paymentType: string; group: string; cardType: string | null; amount: number; change: number; applied: number; tip: number }[] }[];
  totals: Partial<{ grossItems: number; netSales: number; tax: number; coupons: number; serviceCharge: number; billedTotal: number; collected: number; tips: number }>;
}
export interface ProductRow { itemGid: number; itemCode: string | null; name: string; category: number | null; mainCategory: number | null; listPrice: number | null; disabled: boolean; qty: number; revenue: number; orders: number; avgPrice: number | null }
export interface ProductSummary {
  topByQuantity: ProductRow[]; topByRevenue: ProductRow[]; lowestSelling: ProductRow[]; neverSold: ProductRow[];
  categories: { category: number | null; items: number; itemsSold: number; qty: number; revenue: number }[];
  totals: { items: number; itemsSold: number; qty: number; revenue: number }; note: string;
}
export interface PaymentSummary {
  granularity: string;
  totals: { totalPayments: number; paymentRecords: number; orders: number; tendered: number; changeGiven: number; shortfallRecorded: number; tips: number; tippedPayments: number; splitPaymentOrders: number; billedTotal: number; collectedFromTenders: number; ordersWithDifference: number };
  byGroup: { group: string; amount: number; payments: number; tips: number }[]; byType: { paymentType: string; amount: number; payments: number }[];
  cardTypes: { cardType: string; amount: number; payments: number }[]; trend: { period: string; cash: number; card: number; other: number; tips: number }[];
}
export interface PaymentRow { gid: number; orderGid: number; orderNo: string; orderTs: string; paymentType: string; group: string; cardType: string; amount: number; change: number; applied: number; tip: number; billNo: number | null; billTotal: number }
export interface CustomerSummary {
  summary: { uniqueCustomers: number; repeatCustomers: number; avgOrdersPerCustomer: number; avgSpendPerCustomer: number; totalSpend: number; maxOrders: number; paidOrders: number; ordersWithGuestPhone: number; coveragePct: number; repeatRatePct: number };
  frequency: { bucket: string; customers: number }[]; note: string;
}
export interface CustomerRow { id: string; name: string; orders: number; spend: number; avgOrder: number; firstOrder: string; lastOrder: string }
export interface CustomerDetail { id: string; name: string; orders: number; spend: number; firstOrder: string; lastOrder: string; history: { gid: number; orderNo: string; orderTs: string; orderType: string; status: string; total: number; items: number }[] }
export interface Performance {
  summary: { operatingDays: number; orders: number; netSales: number; avgOrdersPerDay: number; revenuePerOperatingDay: number };
  byHour: HourRow[]; peakOrderHour: HourRow | null; peakSalesHour: HourRow | null; byWeekday: WeekdayRow[];
  weekdayVsWeekend: { part: string; orders: number; netSales: number; days: number; netPerDay: number; ordersPerDay: number }[];
  busiestDays: { date: string; weekday: string; orders: number; netSales: number }[]; busiestDaysByOrders: { date: string; weekday: string; orders: number; netSales: number }[];
  heatmap: { dow: number; hour: number; orders: number }[]; note: string;
}
export interface AssistantReply { intent: string; title: string; answer: string; table?: { columns: string[]; rows: (string | number)[][] }; suggestions?: string[] }
export interface ImportRow { id: number; fileName: string; sizeBytes: number; status: string; message: string | null; uploadedBy: string; uploadedAt: string; startedAt: string | null; finishedAt: string | null; rowsRead: number; inserted: number; updated: number; unchanged: number; rejected: number; retryable: boolean }
export interface ReportSheet {
  sheet: string; found: boolean; match?: boolean;
  source?: { rowsRead: number; accepted: number; duplicateGids: number; rejected: number; sums: Record<string, string>; details?: Record<string, number> };
  database?: { rows: number; sums: Record<string, string>; ordersByStatus?: Record<string, number> };
}
export interface ImportDetail extends ImportRow {
  sheets: { sheet: string; rowsRead: number; inserted: number; updated: number; unchanged: number; rejected: number; note: string | null }[];
  rejects: { sheet: string; gid: number | null; reason: string }[];
  report: { allMatch: boolean; note: string; sheets: ReportSheet[] } | null;
}
export interface PosStatus { connector: string | null; lastSuccessAt: string | null; lastOrderGid: number | null; lastOrderTs: string | null; lastError: string | null; failedCount: number; webhookConfigured: boolean; liveOrders: number; historicalOrders: number; state: string }
export interface PosLog { id: number; receivedAt: string; status: string; orders: number; inserted: number; updated: number; unchanged: number; rejected: number; error: string | null; retryable: boolean; retriedAt: string | null }
