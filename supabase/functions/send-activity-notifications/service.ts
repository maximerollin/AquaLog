/** One notification for one phone, as claim_activity_notifications returns it. */
export interface ActivityNotification {
  token: string;
  kind: "session" | "task" | "inhabitants_added" | "inhabitants_removed" | "recovery";
  aquarium_id: string;
  aquarium_name: string;
  actor_name: string | null;
  activities: number;
  task_title: string | null;
  species_id: string | null;
  custom_name: string | null;
  animals: number | null;
}

export interface ActivityStore {
  /** Claims pending activity: it is deleted as it is returned. */
  claim(limit: number): Promise<ActivityNotification[]>;
  forgetTokens(tokens: string[]): Promise<void>;
}

export type SendOutcome = "sent" | "unregistered" | "failed";

export interface PushSender {
  send(token: string, message: FcmMessage): Promise<SendOutcome>;
}

/** The body of an FCM v1 send, without its token. */
export interface FcmMessage {
  data: Record<string, string>;
  android: { priority: "high"; ttl: string };
}

/**
 * A data message: the phone writes the notification in its own language from these fields. They are only what it
 * shows (the Aquarium's and the participant's names, the Tâche's title, the inhabitants' species and number) and the
 * Aquarium's identifier, which opens it. Six hours later the news is stale: FCM drops it.
 */
export function fcmMessage(notification: ActivityNotification): FcmMessage {
  const data: Record<string, string> = {
    type: "activity",
    kind: notification.kind,
    aquarium_id: notification.aquarium_id,
    aquarium_name: notification.aquarium_name,
    activities: String(notification.activities),
  };
  const optional: Array<[string, string | number | null]> = [
    ["actor_name", notification.actor_name],
    ["task_title", notification.task_title],
    ["species_id", notification.species_id],
    ["custom_name", notification.custom_name],
    ["animals", notification.animals],
  ];
  for (const [key, value] of optional) if (value !== null && value !== undefined) data[key] = String(value);
  return { data, android: { priority: "high", ttl: "21600s" } };
}

/**
 * An FCM v1 answer: a token Firebase no longer knows (uninstalled app, cleared data, another project) is forgotten;
 * any other error only loses this notification. A malformed message must never cost the tokens.
 */
export function sendOutcome(status: number, body: unknown): SendOutcome {
  if (status >= 200 && status < 300) return "sent";
  const error = (body as { error?: { message?: string; details?: Array<{ errorCode?: string }> } } | null)?.error;
  const codes = (error?.details ?? []).map((detail) => detail.errorCode);
  if (status === 404 || codes.includes("UNREGISTERED") || codes.includes("SENDER_ID_MISMATCH")) return "unregistered";
  if (status === 400 && /registration token/i.test(error?.message ?? "")) return "unregistered";
  return "failed";
}

export interface DeliveryReport {
  sent: number;
  unregistered: number;
  failed: number;
}

/** Sends every pending notification, a few at a time, and forgets the tokens Firebase refused. */
export async function deliverActivity(
  store: ActivityStore,
  sender: PushSender,
  limit = 500,
  concurrency = 10,
): Promise<DeliveryReport> {
  const report: DeliveryReport = { sent: 0, unregistered: 0, failed: 0 };
  const notifications = await store.claim(limit);
  const gone: string[] = [];
  for (let start = 0; start < notifications.length; start += concurrency) {
    const batch = notifications.slice(start, start + concurrency);
    const outcomes = await Promise.all(batch.map(async (notification) => {
      try {
        return await sender.send(notification.token, fcmMessage(notification));
      } catch {
        return "failed" as const;
      }
    }));
    outcomes.forEach((outcome, index) => {
      report[outcome]++;
      if (outcome === "unregistered") gone.push(batch[index].token);
    });
  }
  if (gone.length > 0) await store.forgetTokens([...new Set(gone)]);
  return report;
}

/** Whether [presented] is `Bearer <secret>`, compared in constant time. */
export function isAuthorized(presented: string | null, secret: string | undefined): boolean {
  if (!secret) return false;
  const expected = new TextEncoder().encode(`Bearer ${secret}`);
  const actual = new TextEncoder().encode(presented ?? "");
  let difference = expected.length ^ actual.length;
  for (let index = 0; index < expected.length; index++) difference |= expected[index] ^ (actual[index] ?? 0);
  return difference === 0;
}
