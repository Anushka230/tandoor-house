import { Component } from '@angular/core';

/** Static reference page: every dashboard figure and the exact POS fields it is calculated from. Mirrors docs/FINANCIAL_DEFINITIONS.md. */
@Component({
  selector: 'app-definitions',
  template: `
  <div class="card def">
    <h3>What counts as a sale</h3>
    <dl>
      <dt>Paid order</dt><dd>An order whose <code>OrderStatus</code> is <b>Paid</b>. Only paid orders feed sales, items, payments, tips and customer figures.</dd>
      <dt>Cancelled order</dt><dd><code>OrderStatus = Cancelled</code>. Counted separately and never included in revenue. Some cancelled orders still have bills or payment headers in the export; they are ignored.</dd>
      <dt>Open order</dt><dd><code>OrderStatus = New</code>: a ticket that was never settled. Counted separately, never in revenue.</dd>
    </dl>
    <h3 style="margin-top:18px">Money: five different measures, never mixed</h3>
    <dl>
      <dt>Gross item sales</dt><dd>Σ <code>Qty × UnitPrice</code> of order lines that are not <code>Void</code> (TH_TblSaleOrderDetail). The value of what was rung up at menu price, before any discount.</dd>
      <dt>Net sales</dt><dd>Σ <code>BillAmount</code> of the order's payment headers (TH_TblSaleOrderPaymentHeader). The bill before tax, as the POS settled it. This is the headline "sales" figure, and what average order value uses.</dd>
      <dt>Discounts</dt><dd>Σ order-level <code>DiscountAmount</code> (TH_TblSaleOrderHeader). Coupons (<code>AllowedCouponAmount</code>) are shown separately.</dd>
      <dt>Tax collected</dt><dd>Σ <code>TaxAmount</code> of the payment headers.</dd>
      <dt>Billed total</dt><dd>Σ <code>TotalAmount</code> of the payment headers: what the customer was asked to pay (net sales + tax, plus any service charge).</dd>
      <dt>Total payments (collected)</dt><dd>Σ (<code>Amount − ChangeAmount</code>) over the <b>payment detail</b> rows. This is money applied to the bill per tender; cash handed over and change returned cancel out. Headers are never added on top, so a split payment is counted once per tender and nothing is counted twice.</dd>
      <dt>Tips / gratuity</dt><dd>Σ <code>TipAmount</code> of the payment detail rows. The order-level <code>GratuityAmount</code> is almost empty in the export and is shown separately. Tip amounts exist only from 2026; earlier years have no tip data (not zero tips). Tips are recorded next to the payment, not inside <code>Amount</code>, so they are not part of Total payments.</dd>
    </dl>
    <div class="note">The header's <code>TenderAmount</code> (cash/card handed over, including change) is <b>not</b> sales, billed total or payments, so it is not used for any headline figure.</div>

    <h3 style="margin-top:18px">Other definitions</h3>
    <dl>
      <dt>Average order value</dt><dd>Net sales ÷ paid orders.</dd>
      <dt>Items sold</dt><dd>Σ <code>Qty</code> of non-void lines on paid orders. A few lines carry negative quantities (corrections); they reduce the total.</dd>
      <dt>Product revenue</dt><dd>Σ <code>Qty × UnitPrice</code> per item (list price × quantity, before discounts, so product totals can be higher than net sales).</dd>
      <dt>Day with sales / operating day</dt><dd>A calendar day with at least one paid order. Opening hours are not in the POS data and are never assumed.</dd>
      <dt>Hour and day of week</dt><dd>From the order timestamp, in the restaurant's local time exactly as the POS stored it (no time-zone shifting).</dd>
      <dt>Order type</dt><dd>The POS <code>OrderType</code> text, with spelling variants merged (CarryOut/Carryout, OpenTable/Open Table). Codes whose meaning the export does not state (DR, TO GO, Carryout Ticket) are left as is. Blank or unreadable values (1,785 orders hold the spreadsheet error <code>#NAME?</code>) are shown as "Unspecified".</dd>
      <dt>Previous period</dt><dd>The same number of days immediately before the selected range. Not shown for All time.</dd>
      <dt>Customers</dt><dd>The POS has no customer records (<code>CustomerGID</code> is 0 everywhere). A guest is recognised only by a valid 10-digit guest phone typed at the till. The number is replaced by a one-way keyed hash plus its last 4 digits at import; it is never stored or shown. E-mail addresses are not imported.</dd>
    </dl>

    <h3 style="margin-top:18px">What the data cannot tell us</h3>
    <dl>
      <dt>Profit and cost</dt><dd>No cost data exists in the export, so profitability is not calculated.</dd>
      <dt>Category names</dt><dd>Only numeric category ids exist; no names are invented.</dd>
      <dt>Live POS</dt><dd>The pipeline is built and simulated, but not yet tested against the real POS.</dd>
    </dl>
  </div>`
})
export class Definitions {}
