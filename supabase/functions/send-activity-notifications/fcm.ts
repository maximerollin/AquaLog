import { type FcmMessage, type PushSender, sendOutcome } from "./service.ts";

/** The fields of a Google service account key this function uses. */
export interface ServiceAccount {
  project_id: string;
  client_email: string;
  private_key: string;
  token_uri?: string;
}

const SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

// An ArrayBuffer, not a Uint8Array: newer TypeScript libraries refuse a view that might sit on a SharedArrayBuffer.
function pemToDer(pem: string): ArrayBuffer {
  const binary = atob(pem.replace(/-----(BEGIN|END) PRIVATE KEY-----/g, "").replace(/\s+/g, ""));
  const der = new Uint8Array(new ArrayBuffer(binary.length));
  for (let index = 0; index < binary.length; index++) der[index] = binary.charCodeAt(index);
  return der.buffer;
}

/** A signed JWT asking Google for an FCM access token (OAuth 2.0 JWT bearer grant). */
export async function signedAssertion(account: ServiceAccount, nowSeconds: number): Promise<string> {
  const encoder = new TextEncoder();
  const header = base64Url(encoder.encode(JSON.stringify({ alg: "RS256", typ: "JWT" })));
  const claims = base64Url(encoder.encode(JSON.stringify({
    iss: account.client_email,
    scope: SCOPE,
    aud: account.token_uri ?? "https://oauth2.googleapis.com/token",
    iat: nowSeconds,
    exp: nowSeconds + 3600,
  })));
  const key = await crypto.subtle.importKey(
    "pkcs8",
    pemToDer(account.private_key),
    { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" },
    false,
    ["sign"],
  );
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, encoder.encode(`${header}.${claims}`));
  return `${header}.${claims}.${base64Url(new Uint8Array(signature))}`;
}

/** Sends through FCM HTTP v1, with an access token reused until a minute before it expires. */
export class FcmSender implements PushSender {
  private accessToken: { value: string; expiresAt: number } | null = null;

  constructor(
    private readonly account: ServiceAccount,
    private readonly fetcher: typeof fetch = fetch,
    private readonly now: () => number = Date.now,
  ) {}

  private async token(): Promise<string> {
    if (this.accessToken && this.accessToken.expiresAt > this.now() + 60_000) return this.accessToken.value;
    const assertion = await signedAssertion(this.account, Math.floor(this.now() / 1000));
    const response = await this.fetcher(this.account.token_uri ?? "https://oauth2.googleapis.com/token", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion }),
    });
    if (!response.ok) throw new Error(`Google OAuth refused the service account: ${response.status}`);
    const granted = await response.json() as { access_token: string; expires_in: number };
    this.accessToken = { value: granted.access_token, expiresAt: this.now() + granted.expires_in * 1000 };
    return granted.access_token;
  }

  async send(token: string, message: FcmMessage) {
    const response = await this.fetcher(
      `https://fcm.googleapis.com/v1/projects/${this.account.project_id}/messages:send`,
      {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${await this.token()}` },
        body: JSON.stringify({ message: { token, ...message } }),
      },
    );
    const body = await response.json().catch(() => null);
    return sendOutcome(response.status, body);
  }
}
