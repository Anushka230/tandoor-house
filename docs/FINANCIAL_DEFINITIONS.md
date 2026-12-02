# Financial definitions (verified against the workbook)

Source tables: `TH_TblSaleOrderHeader` (H), `TH_TblSaleOrderDetail` (D), `TH_TblSaleOrderPaymentHeader` (PH), `TH_TblSaleOrderPaymentDetail` (PD). All figures are per **Paid** order (`H.OrderStatus = 'Paid'`), in USD, in the restaurant's local time. They are computed once per order in `th_order_fin` (see `FinService`), then summed.

| Metric | Definition | Notes |
|---|---|---|
| Paid orders | count of H with status Paid | 92,628 all time |
| Cancelled / Open | status `Cancelled` / `New` | never in revenue (39,541 / 16) |
| Gross item sales | Σ over non-void lines of `D.Qty × D.UnitPrice` | menu price before discounts |
| Net sales | Σ `PH.BillAmount` | pre-tax bill as settled by the POS; used for AOV |
| Discounts | Σ `H.DiscountAmount` | coupons (`PH.AllowedCouponAmount`) shown separately |
| Tax | Σ `PH.TaxAmount` | |
| Billed total | Σ `PH.TotalAmount` | = net + tax (+ service charge): true for 92,620 of 92,628 paid orders |
| Total payments (collected) | Σ `PD.Amount − PD.ChangeAmount` | per payment **detail**; headers are never added on top, so split payments count once |
| Cash / Card / Other | same, grouped by `PD.PaymentType` (Cash / CreditCard / everything else: Check, GiftCert) | |
| Tips | Σ `PD.TipAmount` | only 2026 has tip data; `H.GratuityAmount` (24 USD in total) shown separately |
| Average order value | Net sales ÷ paid orders | |
| Items sold | Σ `D.Qty` over non-void lines | negative-quantity correction lines reduce it |
| Product revenue | Σ `Qty × UnitPrice` per item | before discounts, can exceed net sales |
| Operating day | calendar day with ≥ 1 paid order | opening hours are not in the data and are not assumed |

## Why the measures are kept apart

* `H.TenderAmount` is what the guest handed over **including change**. It is not sales, not billed total, not payments. Its all-time sum (4,916,106.11) is imported and reconciled but not used in any headline figure.
* `PH.BillAmount` (net) ≠ `PH.TotalAmount` (billed) ≠ `Σ(PD.Amount − PD.ChangeAmount)` (collected). On this data: net 4,438,066.93; tax 434,548.82; billed 4,880,363.33; collected 4,897,144.08.
* **Known source discrepancy:** collected exceeds billed by 16,780.75 in total. 578 paid orders (0.6%) differ by more than 2 cents (525 over, 53 under; 318 by more than 20 USD). This is a property of the POS records, not of the import (reconciliation proves the import is exact). Tips are not inside `Amount` (in 2026 collected ≈ billed although 4,847.07 of tips were recorded). The Payments page shows the gap and the number of orders involved.
* Rounding: money is stored to cents (half away from zero). Summing unrounded floats from the raw file differs from the database total by 0.88 USD over 4.9 M; rounding each row first reproduces it exactly.

## Order types

Spelling variants merged only (CarryOut/Carryout, OpenTable/Open Table, DineIn/Dine-in, TO GO/To Go). `DR`, `Carryout Ticket`, `Fast Sale`, `To Go` keep their POS names because the export does not say what they mean. The Excel error `#NAME?` (1,785 orders) appears as "Unspecified". There is no Delivery type in the data.

## Customers

`CustomerGID` is 0/NULL for all orders. A guest is identified by a valid 10-digit `GuestPhone` (placeholders like 1231231234, 1234567890 and numbers starting with 0/1 are ignored). The phone is converted at import to `HMAC-SHA256(PRIVACY_KEY, digits)` (first 16 hex characters) plus its last 4 digits; the number itself is never stored or returned. E-mail addresses are not imported. Identified guests cover only ~4% of paid orders (1,710 guests), so customer figures describe those guests only.
