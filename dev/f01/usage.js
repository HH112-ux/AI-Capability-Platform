export function usageInfo(run) {
  const u = run.usage ?? {};
  const pending = ["RUNNING", "QUEUED"].includes(run.status);
  const status = u.usageStatus ?? (u.providerAttempts > 0 && typeof u.estimated === "boolean"
    ? (u.estimated ? "ESTIMATED" : "CONFIRMED") : null);
  const known = ["CONFIRMED", "ESTIMATED"].includes(status);
  const label = known ? (status === "CONFIRMED" ? "已确认" : "估算") : pending ? "等待回执" : "待核对";
  const tokens = n => known && Number.isSafeInteger(n) ? n.toLocaleString() : "—";
  const cost = known && u.costStatus === "ESTIMATED" && u.pricingConfigured === true && /^[A-Z]{3}$/.test(u.currency) &&
    Number.isSafeInteger(u.costMicrounits) && u.costMicrounits >= 0 ? (u.costMicrounits / 1000000).toFixed(6) + " " + u.currency + "（估算）" : "未知";
  return {label, cost, input: tokens(u.inputTokens), output: tokens(u.outputTokens)};
}
