/** Closed operational notifications. No account IDs, receipt tokens, emails or Aquarium content. */
export function paymentNotification(value: Record<string, unknown>, project: string): Record<string, unknown> | null {
  if (!/^[a-z0-9]+(?:-[a-z0-9]+)*$/.test(project)) throw new Error("Invalid LogSnag project");
  if (value.store !== "PLAY_STORE" || !["PRODUCTION", "SANDBOX"].includes(String(value.environment))) return null;
  const product = typeof value.product_id === "string" ? value.product_id.split(":")[0] : "";
  const plan = product === "aqualog_pro_annual" ? "annual" : product === "aqualog_pro_lifetime" ? "lifetime" : null;
  if (!plan) return null;
  const paid = typeof value.price === "number" && value.price > 0;
  const labels: Record<string, string> = {
    INITIAL_PURCHASE: value.period_type === "TRIAL" ? "Essai démarré" : paid ? "Paiement confirmé" : "Abonnement activé",
    RENEWAL: paid ? "Paiement confirmé" : "Droit renouvelé",
    NON_RENEWING_PURCHASE: "Achat à vie confirmé",
    CANCELLATION: "Annulation signalée",
    EXPIRATION: "Droit Pro expiré",
    BILLING_ISSUE: "Incident de paiement",
  };
  const event = labels[String(value.type)];
  if (!event) return null;
  const sandbox = value.environment === "SANDBOX";
  return { project, channel: sandbox ? "payments-test" : "payments", event, icon: "💳", notify: !sandbox,
    tags: { plan, environment: sandbox ? "sandbox" : "production" } };
}

/**
 * The LogSnag Insights counter a payment adds one to, or null. A paid annual start counts once, whether
 * paid at once or when its trial converts; a sandbox payment counts apart, under « Test ».
 */
export function paymentInsight(value: Record<string, unknown>, project: string): Record<string, unknown> | null {
  const notification = paymentNotification(value, project);
  if (!notification) return null;
  const plan = (notification.tags as Record<string, string>).plan;
  const paid = typeof value.price === "number" && value.price > 0;
  const trial = value.period_type === "TRIAL";
  let counter: [string, string] | null = null;
  if (value.type === "INITIAL_PURCHASE" && trial) counter = ["Essais démarrés", "⏳"];
  else if (plan === "annual" && paid &&
    ((value.type === "INITIAL_PURCHASE") || (value.type === "RENEWAL" && value.is_trial_conversion === true))) {
    counter = ["Abonnements annuels", "📅"];
  } else if (plan === "lifetime" && value.type === "NON_RENEWING_PURCHASE") counter = ["Achats à vie", "💎"];
  if (!counter) return null;
  const sandbox = value.environment === "SANDBOX";
  return { project, title: sandbox ? `Test ${counter[0]}` : counter[0], icon: counter[1], value: { $inc: 1 } };
}

export type DeliveryDependencies = {
  claim(hash: string): Promise<"claimed" | "sent" | "busy">;
  complete(hash: string, delivered: boolean): Promise<void>;
  send(payload: Record<string, unknown>): Promise<void>;
  increment(insight: Record<string, unknown>): Promise<void>;
};
export async function deliverPaymentNotification(
  event: Record<string, unknown>, project: string, dependencies: DeliveryDependencies,
): Promise<void> {
  const payload = paymentNotification(event, project);
  if (!payload) return;
  if (typeof event.id !== "string" || !event.id || event.id.length > 200) throw new Error("Missing event identity");
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(event.id));
  const hash = [...new Uint8Array(digest)].map((byte) => byte.toString(16).padStart(2, "0")).join("");
  const claim = await dependencies.claim(hash);
  if (claim === "sent") return;
  if (claim === "busy") throw new Error("Notification delivery is in progress");
  try {
    await dependencies.send(payload);
  } catch (_error) {
    await dependencies.complete(hash, false);
    throw new Error("Notification delivery needs retry");
  }
  // Best effort, once the feed entry is sent: a retry for the counter alone would repeat that entry.
  const insight = paymentInsight(event, project);
  if (insight) {
    try { await dependencies.increment(insight); } catch (_error) { /* the counter misses one */ }
  }
  await dependencies.complete(hash, true);
}
