import { FcmSender, signedAssertion } from "./fcm.ts";
import {
  type ActivityNotification,
  deliverActivity,
  fcmMessage,
  type FcmMessage,
  isAuthorized,
  type SendOutcome,
  sendOutcome,
} from "./service.ts";

function assertEquals(actual: unknown, expected: unknown, message: string) {
  if (JSON.stringify(actual) !== JSON.stringify(expected)) {
    throw new Error(`${message}: ${JSON.stringify(actual)} !== ${JSON.stringify(expected)}`);
  }
}

const task: ActivityNotification = {
  token: "phone-1",
  kind: "task",
  aquarium_id: "27000000-0000-0000-0000-000000000001",
  aquarium_name: "Salon",
  actor_name: "Léa",
  activities: 1,
  task_title: "Water change",
  species_id: null,
  custom_name: null,
  animals: null,
};

Deno.test("a data message carries only what the notification shows, as strings", () => {
  assertEquals(fcmMessage(task), {
    data: {
      type: "activity",
      kind: "task",
      aquarium_id: task.aquarium_id,
      aquarium_name: "Salon",
      activities: "1",
      actor_name: "Léa",
      task_title: "Water change",
    },
    android: { priority: "high", ttl: "21600s" },
  }, "task message");
  assertEquals(
    fcmMessage({ ...task, kind: "inhabitants_added", actor_name: null, task_title: null, species_id: "neon-tetra", animals: 6 }).data,
    {
      type: "activity",
      kind: "inhabitants_added",
      aquarium_id: task.aquarium_id,
      aquarium_name: "Salon",
      activities: "1",
      species_id: "neon-tetra",
      animals: "6",
    },
    "inhabitants message without a display name",
  );
});

Deno.test("only a token Firebase no longer knows is forgotten", () => {
  assertEquals(sendOutcome(200, { name: "projects/p/messages/1" }), "sent", "success");
  assertEquals(sendOutcome(404, { error: { details: [{ errorCode: "UNREGISTERED" }] } }), "unregistered", "unregistered");
  assertEquals(sendOutcome(403, { error: { details: [{ errorCode: "SENDER_ID_MISMATCH" }] } }), "unregistered", "other project");
  assertEquals(
    sendOutcome(400, { error: { message: "The registration token is not a valid FCM registration token" } }),
    "unregistered",
    "malformed token",
  );
  assertEquals(sendOutcome(400, { error: { message: "Invalid JSON payload received." } }), "failed", "bad message keeps tokens");
  assertEquals(sendOutcome(429, null), "failed", "quota");
  assertEquals(sendOutcome(503, null), "failed", "outage");
});

Deno.test("delivery sends every claimed notification and forgets refused tokens once", async () => {
  const claimed = Array.from({ length: 23 }, (_, index) => ({ ...task, token: `phone-${index % 12}` }));
  const forgotten: string[][] = [];
  const sent: string[] = [];
  const report = await deliverActivity(
    { claim: (limit) => Promise.resolve(claimed.slice(0, limit)), forgetTokens: (tokens) => { forgotten.push(tokens); return Promise.resolve(); } },
    {
      send(token: string, _message: FcmMessage): Promise<SendOutcome> {
        sent.push(token);
        if (token === "phone-3") return Promise.resolve("unregistered");
        if (token === "phone-4") return Promise.reject(new Error("network"));
        return Promise.resolve("sent");
      },
    },
    500,
    5,
  );
  assertEquals(sent.length, 23, "every notification is sent");
  assertEquals(report, { sent: 19, unregistered: 2, failed: 2 }, "report");
  assertEquals(forgotten, [["phone-3"]], "refused token forgotten once");
});

Deno.test("nothing claimed sends and forgets nothing", async () => {
  const report = await deliverActivity(
    { claim: () => Promise.resolve([]), forgetTokens: () => Promise.reject(new Error("not expected")) },
    { send: () => Promise.reject(new Error("not expected")) },
  );
  assertEquals(report, { sent: 0, unregistered: 0, failed: 0 }, "empty");
});

Deno.test("only the database's secret is accepted", () => {
  assertEquals(isAuthorized("Bearer s3cret", "s3cret"), true, "right secret");
  assertEquals(isAuthorized("Bearer s3cre", "s3cret"), false, "shorter");
  assertEquals(isAuthorized("Bearer s3cret!", "s3cret"), false, "longer");
  assertEquals(isAuthorized(null, "s3cret"), false, "missing");
  assertEquals(isAuthorized("Bearer ", undefined), false, "unconfigured");
  assertEquals(isAuthorized("Bearer ", ""), false, "empty secret");
});

async function serviceAccount() {
  const keys = await crypto.subtle.generateKey(
    { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" },
    true,
    ["sign", "verify"],
  ) as CryptoKeyPair;
  const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", keys.privateKey));
  let binary = "";
  for (const byte of der) binary += String.fromCharCode(byte);
  const pem = `-----BEGIN PRIVATE KEY-----\n${btoa(binary).match(/.{1,64}/g)!.join("\n")}\n-----END PRIVATE KEY-----\n`;
  return {
    account: { project_id: "aquagenda-test", client_email: "push@aquagenda-test.iam.gserviceaccount.com", private_key: pem },
    publicKey: keys.publicKey,
  };
}

function decode(part: string) {
  const padded = part.replace(/-/g, "+").replace(/_/g, "/");
  return Uint8Array.from(atob(padded + "=".repeat((4 - padded.length % 4) % 4)), (char) => char.charCodeAt(0));
}

Deno.test("the OAuth assertion is signed by the service account for the messaging scope", async () => {
  const { account, publicKey } = await serviceAccount();
  const [header, claims, signature] = (await signedAssertion(account, 1_000)).split(".");
  const valid = await crypto.subtle.verify(
    "RSASSA-PKCS1-v1_5", publicKey, decode(signature), new TextEncoder().encode(`${header}.${claims}`),
  );
  assertEquals(valid, true, "signature");
  assertEquals(JSON.parse(new TextDecoder().decode(decode(claims))), {
    iss: account.client_email,
    scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token",
    iat: 1_000,
    exp: 4_600,
  }, "claims");
});

Deno.test("FCM gets the token and message, with one access token reused until it nearly expires", async () => {
  const { account } = await serviceAccount();
  const calls: Array<{ url: string; body: string; authorization: string | null }> = [];
  let now = 0;
  const fetcher = ((input: string | URL | Request, init?: RequestInit) => {
    const url = String(input);
    calls.push({ url, body: String(init?.body), authorization: new Headers(init?.headers).get("Authorization") });
    if (url.startsWith("https://oauth2.googleapis.com")) {
      return Promise.resolve(Response.json({ access_token: `access-${calls.length}`, expires_in: 3600 }));
    }
    return Promise.resolve(Response.json({ name: "projects/aquagenda-test/messages/1" }));
  }) as typeof fetch;
  const sender = new FcmSender(account, fetcher, () => now);

  assertEquals(await sender.send("phone-1", fcmMessage(task)), "sent", "first send");
  now = 3_000_000;
  assertEquals(await sender.send("phone-2", fcmMessage(task)), "sent", "second send");
  now = 3_560_000;
  await sender.send("phone-3", fcmMessage(task));

  assertEquals(calls.map((call) => call.url.split("/")[2]), [
    "oauth2.googleapis.com", "fcm.googleapis.com", "fcm.googleapis.com", "oauth2.googleapis.com", "fcm.googleapis.com",
  ], "a new access token only near its expiry");
  assertEquals(calls[1].url, "https://fcm.googleapis.com/v1/projects/aquagenda-test/messages:send", "project endpoint");
  assertEquals(calls[1].authorization, "Bearer access-1", "access token");
  assertEquals(JSON.parse(calls[1].body), { message: { token: "phone-1", ...fcmMessage(task) } }, "message body");
});
