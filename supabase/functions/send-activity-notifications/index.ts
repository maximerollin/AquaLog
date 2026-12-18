import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { FcmSender, type ServiceAccount } from "./fcm.ts";
import { type ActivityNotification, deliverActivity, isAuthorized } from "./service.ts";

// Kept between requests while the worker lives, with its access token.
let sender: { key: string; value: FcmSender } | null = null;

// Called by the database (pg_net) after activity is recorded, with the shared secret Vault holds.
Deno.serve(async (request) => {
  if (request.method !== "POST") return new Response("Method not allowed", { status: 405 });
  if (!isAuthorized(request.headers.get("Authorization"), Deno.env.get("AQUALOG_ACTIVITY_PUSH_SECRET"))) {
    return new Response("Unauthorized", { status: 401 });
  }
  const serviceAccount = Deno.env.get("FCM_SERVICE_ACCOUNT");
  if (!serviceAccount) return new Response("Push unavailable", { status: 503 });

  const client = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const report = await deliverActivity(
    {
      async claim(limit) {
        const { data, error } = await client.rpc("claim_activity_notifications", { p_limit: limit });
        if (error) throw error;
        return data as ActivityNotification[];
      },
      async forgetTokens(tokens) {
        const { error } = await client.rpc("forget_push_tokens", { p_tokens: tokens });
        if (error) throw error;
      },
    },
    (sender?.key === serviceAccount ? sender : (sender = {
      key: serviceAccount,
      value: new FcmSender(JSON.parse(serviceAccount) as ServiceAccount),
    })).value,
  );
  // Counts only: no token, name or title is logged.
  return Response.json(report);
});
