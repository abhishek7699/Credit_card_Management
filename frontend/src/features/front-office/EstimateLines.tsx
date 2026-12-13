import { formatMoney } from './format';
import type { BillEstimate } from './types';

/** The estimated bill, line by line (cost code, description, amount), then the estimated total. Display only:
 *  every figure is the server's, from the same calculation as the checkout bill. */
export function EstimateLines({ estimate }: { estimate: BillEstimate }) {
  return (
    <div data-testid="estimate">
      <dl className="space-y-1 text-sm">
        {estimate.lines.map((line) => (
          <div key={line.costCode} className="flex justify-between gap-2" data-testid={`estimate-line-${line.costCode}`}>
            <dt className="text-slate-700">
              <span className="font-mono text-xs text-slate-600">{line.costCode}</span> {line.description}
            </dt>
            <dd className="font-medium">{formatMoney(line.amount)}</dd>
          </div>
        ))}
        <div className="flex justify-between gap-2 border-t border-slate-200 pt-2 text-base">
          <dt className="font-semibold">Estimated total</dt>
          <dd data-testid="estimate-total" className="font-bold">
            {formatMoney(estimate.estimatedTotal)}
          </dd>
        </div>
      </dl>
      <p className="mt-2 text-xs text-slate-600">Extras such as room service or the minibar are added at checkout.</p>
    </div>
  );
}
