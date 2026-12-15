import { createClient, type SupabaseClient } from "jsr:@supabase/supabase-js@2";

const url = Deno.env.get("SUPABASE_URL")!;
const anonymousKey = Deno.env.get("SUPABASE_ANON_KEY")!;
const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!;

type Operation = {
  key: string;
  type: string;
  id: string;
  baseVersion?: number;
  payload: Record<string, unknown>;
};

async function upsert(client: SupabaseClient, operation: Operation) {
  const result = await client.rpc("apply_sync_operation", {
    p_operation_key: operation.key,
    p_entity_type: operation.type,
    p_entity_id: operation.id,
    p_kind: "upsert",
    p_client_updated_at_epoch_millis: Date.now(),
    p_base_server_version: operation.baseVersion ?? 0,
    p_payload: operation.payload,
  });
  if (result.error) throw result.error;
}

Deno.test("a Member syncs a shared Aquarium both ways while a stranger stays out", async () => {
  const admin = createClient(url, serviceRoleKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const suffix = crypto.randomUUID();
  const password = `Aq!${suffix}`;
  const created = await Promise.all(
    ["owner", "member", "stranger"].map((role) =>
      admin.auth.admin.createUser({
        email: `share-${role}-${suffix}@example.com`,
        password,
        email_confirm: true,
      })
    ),
  );
  const [ownerId, memberId, strangerId] = created.map((user) => {
    if (user.error || !user.data.user) throw user.error ?? new Error("isolated user was not created");
    return user.data.user.id;
  });
  const aquariumId = crypto.randomUUID();
  const parameterId = crypto.randomUUID();
  const ownerSessionId = crypto.randomUUID();
  const memberSessionId = crypto.randomUUID();
  const memberMeasurementId = crypto.randomUUID();

  const signIn = async (role: string) => {
    const client = createClient(url, anonymousKey, {
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const signedIn = await client.auth.signInWithPassword({
      email: `share-${role}-${suffix}@example.com`,
      password,
    });
    if (signedIn.error) throw signedIn.error;
    return client;
  };

  try {
    const [owner, member, stranger] = await Promise.all(
      ["owner", "member", "stranger"].map(signIn),
    );

    await upsert(owner, {
      key: `aquarium-${suffix}`,
      type: "aquarium",
      id: aquariumId,
      payload: {
        id: aquariumId,
        name: "Salon",
        volume: 120,
        volume_unit: "liters",
        created_at_epoch_millis: 1700000000000,
        profile: "established",
        is_archived: false,
      },
    });
    await upsert(owner, {
      key: `parameter-${suffix}`,
      type: "parameter_definition",
      id: parameterId,
      payload: {
        id: parameterId,
        aquarium_id: aquariumId,
        parameter: "temperature",
        is_active: true,
        position: 0,
        unit: "°C",
        precision: 1,
        indicative_minimum: 23,
        indicative_maximum: 27,
      },
    });
    await upsert(owner, {
      key: `owner-session-${suffix}`,
      type: "session",
      id: ownerSessionId,
      payload: {
        id: ownerSessionId,
        aquarium_id: aquariumId,
        occurred_at_epoch_millis: 1700000100000,
        created_at_epoch_millis: 1700000100000,
      },
    });

    // Joining comes with #100; until then the service role adds the Member.
    const joined = await admin.from("aquarium_members").insert({
      aquarium_id: aquariumId,
      account_id: memberId,
      role: "member",
    });
    if (joined.error) throw joined.error;
    // The Member's pull is the same request the app sends.
    const aquariums = await member.from("aquariums").select("*,pro_covered");
    if (aquariums.error) throw aquariums.error;
    if (aquariums.data.length !== 1 || aquariums.data[0].id !== aquariumId) {
      throw new Error("the Member did not download the shared Aquarium");
    }
    // Coverage by an active owner Pro is checked in aquarium_members.test.sql: the service role has no
    // write grant on pro_entitlements.
    if (aquariums.data[0].pro_covered !== false) {
      throw new Error("a Free owner's Aquarium is reported as covered by Pro");
    }
    const downloaded = await member.from("sessions").select("id,created_by");
    if (downloaded.error) throw downloaded.error;
    if (downloaded.data.length !== 1 || downloaded.data[0].created_by !== ownerId) {
      throw new Error("the Member did not download the owner's Session with its author");
    }

    await upsert(member, {
      key: `member-session-${suffix}`,
      type: "session",
      id: memberSessionId,
      payload: {
        id: memberSessionId,
        aquarium_id: aquariumId,
        occurred_at_epoch_millis: 1700000200000,
        created_at_epoch_millis: 1700000200000,
      },
    });
    await upsert(member, {
      key: `member-measurement-${suffix}`,
      type: "measurement",
      id: memberMeasurementId,
      payload: {
        id: memberMeasurementId,
        session_id: memberSessionId,
        parameter_definition_id: parameterId,
        value: 25.5,
      },
    });

    const ownerSessions = await owner.from("sessions").select("id,account_id,created_by").eq("id", memberSessionId);
    if (ownerSessions.error) throw ownerSessions.error;
    const uploaded = ownerSessions.data[0];
    if (!uploaded || uploaded.account_id !== ownerId || uploaded.created_by !== memberId) {
      throw new Error("the owner did not receive the Member's Session under their Aquarium");
    }
    const ownerMeasurements = await owner.from("measurements").select("value,created_by").eq("id", memberMeasurementId);
    if (ownerMeasurements.error) throw ownerMeasurements.error;
    if (ownerMeasurements.data[0]?.value !== 25.5 || ownerMeasurements.data[0]?.created_by !== memberId) {
      throw new Error("the owner did not receive the Member's Measurement");
    }

    for (const table of ["aquariums", "sessions", "measurements", "aquarium_members"]) {
      const isolated = await stranger.from(table).select("*");
      if (isolated.error) throw isolated.error;
      if (isolated.data.length !== 0) throw new Error(`a stranger could read ${table}`);
    }
    const intrusion = await stranger.rpc("apply_sync_operation", {
      p_operation_key: `stranger-${suffix}`,
      p_entity_type: "session",
      p_entity_id: crypto.randomUUID(),
      p_kind: "upsert",
      p_client_updated_at_epoch_millis: Date.now(),
      p_base_server_version: 0,
      p_payload: {
        aquarium_id: aquariumId,
        occurred_at_epoch_millis: 1,
        created_at_epoch_millis: 1,
      },
    });
    if (!intrusion.error) throw new Error("a stranger wrote into the shared Aquarium");
  } finally {
    for (const table of ["measurements", "sessions", "parameter_definitions", "aquariums"]) {
      await admin.from(table).delete().eq("account_id", ownerId);
    }
    for (const id of [ownerId, memberId, strangerId]) await admin.auth.admin.deleteUser(id);
  }
});
