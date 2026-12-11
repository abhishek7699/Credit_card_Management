import { useGetBillQuery } from './bookingApi';
import { alertError, stateText } from '../../components/ui';

const money = (amount: number, currency: string) =>
  new Intl.NumberFormat('en-US', { style: 'currency', currency }).format(amount);

/** The itemized bill on the checkout payment screen. It only shows what the bill endpoint returns: every line,
 *  the subtotal, the taxes and the total were worked out by the backend, and nothing here adds anything up. */
export function BillTable({ bookingId }: { bookingId: string }) {
  const { data: bill, isLoading, isError } = useGetBillQuery(bookingId);

  if (isLoading) return <p className={stateText}>Loading the bill…</p>;
  if (isError || !bill) {
    return (
      <p role="alert" className={alertError}>
        The itemized bill could not be loaded.
      </p>
    );
  }

  return (
    <table className="w-full text-left text-base text-gray-900">
      <caption className="mb-2 text-left text-base font-semibold text-gray-900">Bill</caption>
      <thead>
        <tr className="border-b border-gray-300 text-sm text-gray-600">
          <th scope="col" className="py-2 pr-3 font-medium">Cost code</th>
          <th scope="col" className="py-2 pr-3 font-medium">Description</th>
          <th scope="col" className="py-2 text-right font-medium">Amount</th>
        </tr>
      </thead>
      <tbody>
        {bill.lines.map((line, index) => (
          <tr key={`${line.costCode}-${index}`} className="border-b border-gray-100">
            <td className="py-2 pr-3 font-mono text-sm">{line.costCode}</td>
            <td className="py-2 pr-3">{line.description}</td>
            <td className="py-2 text-right tabular-nums">{money(line.amount, bill.currency)}</td>
          </tr>
        ))}
      </tbody>
      <tfoot>
        <tr>
          <th scope="row" colSpan={2} className="pt-3 pr-3 text-left font-medium">Subtotal</th>
          <td className="pt-3 text-right tabular-nums">{money(bill.subtotal, bill.currency)}</td>
        </tr>
        <tr>
          <th scope="row" colSpan={2} className="pr-3 text-left font-medium">Taxes</th>
          <td className="text-right tabular-nums">{money(bill.totalTax, bill.currency)}</td>
        </tr>
        <tr className="text-lg font-semibold">
          <th scope="row" colSpan={2} className="pt-1 pr-3 text-left">Total</th>
          <td className="pt-1 text-right tabular-nums">{money(bill.grandTotal, bill.currency)}</td>
        </tr>
      </tfoot>
    </table>
  );
}
