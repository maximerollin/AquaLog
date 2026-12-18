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

    // The real invitation flow, over the same RPCs the app calls.
    for (const [client, accountId, name] of [[owner, ownerId, "Max"], [member, memberId, "Léa"]] as const) {
      const named = await client.from("profiles").upsert({ account_id: accountId, display_name: name });
      if (named.error) throw named.error;
    }
    const invitation = await owner.rpc("create_aquarium_invitation", { p_aquarium_id: aquariumId });
    if (invitation.error) throw invitation.error;
    const token = invitation.data.token as string;
    const signedOut = createClient(url, anonymousKey, {
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const anonymousAttempt = await signedOut.rpc("accept_aquarium_invitation", { p_token: token });
    if (!anonymousAttempt.error) throw new Error("a signed-out caller used an invitation");
    const preview = await member.rpc("preview_aquarium_invitation", { p_token: token });
    if (preview.error) throw preview.error;
    if (preview.data.status !== "ready" || preview.data.aquarium_name !== "Salon" || preview.data.owner_name !== "Max") {
      throw new Error("the invited account did not see who invites it and where");
    }
    const joined = await member.rpc("accept_aquarium_invitation", { p_token: token });
    if (joined.error) throw joined.error;
    if (joined.data.status !== "joined") throw new Error(`the invitation was refused: ${joined.data.status}`);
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

    // The owner's Tâche, done by the Member: the owner's pull says who did it.
    const taskId = crypto.randomUUID();
    const occurrenceId = crypto.randomUUID();
    const occurrence = {
      id: occurrenceId,
      task_id: taskId,
      aquarium_id: aquariumId,
      title: "Water change",
      due_year: 2027,
      due_month: 1,
      due_day: 10,
      minute_of_day: null,
      time_zone_id: "Europe/Paris",
      resolution: null,
      resolved_at_epoch_millis: null,
      maintenance_action_type: "water_change",
    };
    await upsert(owner, {
      key: `task-${suffix}`,
      type: "task",
      id: taskId,
      payload: {
        id: taskId,
        aquarium_id: aquariumId,
        title: "Water change",
        recurrence: "weekly",
        monthly_anchor_day: 10,
        maintenance_action_type: "water_change",
      },
    });
    await upsert(owner, { key: `occurrence-${suffix}`, type: "task_occurrence", id: occurrenceId, payload: occurrence });
    await upsert(member, {
      key: `member-done-${suffix}`,
      type: "task_occurrence",
      id: occurrenceId,
      baseVersion: 1,
      payload: { ...occurrence, resolution: "completed", resolved_at_epoch_millis: 1700000300000 },
    });
    const done = await owner.from("task_occurrences").select("resolution,created_by,resolved_by").eq("id", occurrenceId);
    if (done.error) throw done.error;
    if (done.data[0]?.resolution !== "completed" || done.data[0]?.created_by !== ownerId || done.data[0]?.resolved_by !== memberId) {
      throw new Error("the owner did not learn that the Member did the Tâche");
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

    // Removed, the Member loses access and the link they used no longer works.
    const removed = await owner.rpc("remove_aquarium_member", { p_aquarium_id: aquariumId, p_account_id: memberId });
    if (removed.error) throw removed.error;
    const afterRemoval = await member.from("aquariums").select("id");
    if (afterRemoval.error) throw afterRemoval.error;
    if (afterRemoval.data.length !== 0) throw new Error("a removed Member still reads the Aquarium");
    const comeback = await member.rpc("accept_aquarium_invitation", { p_token: token });
    if (comeback.error) throw comeback.error;
    if (comeback.data.status !== "invalid") throw new Error("a removed Member came back with the same link");
    const kept = await owner.from("sessions").select("id").eq("id", memberSessionId);
    if (kept.error) throw kept.error;
    if (kept.data.length !== 1) throw new Error("the removed Member's Session left the Aquarium's history");
  } finally {
    for (const table of ["task_occurrences", "tasks", "measurements", "sessions", "parameter_definitions", "aquariums"]) {
      await admin.from(table).delete().eq("account_id", ownerId);
    }
    for (const id of [ownerId, memberId, strangerId]) await admin.auth.admin.deleteUser(id);
  }
});

Deno.test("a Member recovers a shared Aquarium after its owner deletes their account", async () => {
  const admin = createClient(url, serviceRoleKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });
  const suffix = crypto.randomUUID();
  const password = `Aq!${suffix}`;
  const roles = ["owner", "first", "second"];
  const created = await Promise.all(
    roles.map((role) =>
      admin.auth.admin.createUser({
        email: `recover-${role}-${suffix}@example.com`,
        password,
        email_confirm: true,
      })
    ),
  );
  const [ownerId, firstId, secondId] = created.map((user) => {
    if (user.error || !user.data.user) throw user.error ?? new Error("isolated user was not created");
    return user.data.user.id;
  });
  const aquariumId = crypto.randomUUID();
  const ownerSessionId = crypto.randomUUID();

  const signIn = async (role: string) => {
    const client = createClient(url, anonymousKey, {
      auth: { persistSession: false, autoRefreshToken: false },
    });
    const signedIn = await client.auth.signInWithPassword({
      email: `recover-${role}-${suffix}@example.com`,
      password,
    });
    if (signedIn.error) throw signedIn.error;
    return client;
  };
  const session = (key: string, id: string) => ({
    key: `${key}-${suffix}`,
    type: "session",
    id,
    payload: {
      id,
      aquarium_id: aquariumId,
      occurred_at_epoch_millis: 1700000100000,
      created_at_epoch_millis: 1700000100000,
    },
  });

  try {
    const [owner, first, second] = await Promise.all(roles.map(signIn));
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
    await upsert(owner, session("owner-session", ownerSessionId));
    for (const [client, accountId, name] of [[owner, ownerId, "Max"], [first, firstId, "Léa"], [second, secondId, "Tom"]] as const) {
      const named = await client.from("profiles").upsert({ account_id: accountId, display_name: name });
      if (named.error) throw named.error;
    }
    const invitation = await owner.rpc("create_aquarium_invitation", { p_aquarium_id: aquariumId });
    if (invitation.error) throw invitation.error;
    for (const member of [first, second]) {
      const joined = await member.rpc("accept_aquarium_invitation", { p_token: invitation.data.token });
      if (joined.error) throw joined.error;
      if (joined.data.status !== "joined") throw new Error(`the invitation was refused: ${joined.data.status}`);
    }

    // The account is deleted through Auth, as the delete-account function finally does.
    const deleted = await admin.auth.admin.deleteUser(ownerId);
    if (deleted.error) throw deleted.error;

    // The Members' pull is the same request the app sends.
    const waiting = await first.from("aquariums").select("*,pro_covered");
    if (waiting.error) throw waiting.error;
    const kept = waiting.data[0];
    if (waiting.data.length !== 1 || kept.id !== aquariumId || !kept.awaiting_recovery_since) {
      throw new Error("the shared Aquarium did not wait for its Members");
    }
    if (kept.account_id === ownerId || kept.pro_covered !== false) {
      throw new Error("the waiting Aquarium still belongs to its deleted owner");
    }
    const participants = await first.from("aquarium_members").select("account_id,role");
    if (participants.error) throw participants.error;
    if (participants.data.length !== 2 || participants.data.some((row) => row.role === "owner")) {
      throw new Error("the waiting Aquarium still lists an owner");
    }
    const history = await first.from("sessions").select("id,created_by").eq("id", ownerSessionId);
    if (history.error) throw history.error;
    if (history.data.length !== 1 || history.data[0].created_by !== null) {
      throw new Error("the deleted owner's Session did not stay without an author");
    }
    const ownerName = await first.from("profiles").select("account_id").eq("account_id", ownerId);
    if (ownerName.error) throw ownerName.error;
    if (ownerName.data.length !== 0) throw new Error("the deleted owner's name is still readable");
    await upsert(first, session("waiting-session", crypto.randomUUID()));

    const recovered = await second.rpc("recover_aquarium", { p_aquarium_id: aquariumId });
    if (recovered.error) throw recovered.error;
    if (recovered.data.status !== "recovered") throw new Error(`recovering was refused: ${recovered.data.status}`);
    const late = await first.rpc("recover_aquarium", { p_aquarium_id: aquariumId });
    if (late.error) throw late.error;
    if (late.data.status !== "taken") throw new Error(`a second recovery was not told it came late: ${late.data.status}`);

    const afterRecovery = await first.from("aquariums").select("account_id,awaiting_recovery_since");
    if (afterRecovery.error) throw afterRecovery.error;
    if (afterRecovery.data[0]?.account_id !== secondId || afterRecovery.data[0]?.awaiting_recovery_since !== null) {
      throw new Error("the Members do not see who recovered the Aquarium");
    }
    const sessions = await second.from("sessions").select("account_id");
    if (sessions.error) throw sessions.error;
    if (sessions.data.length !== 2 || sessions.data.some((row) => row.account_id !== secondId)) {
      throw new Error("the history did not move to the Member who recovered the Aquarium");
    }
  } finally {
    // Deleting the accounts deletes what they own, the recovered Aquarium included.
    for (const id of [firstId, secondId, ownerId]) await admin.auth.admin.deleteUser(id);
  }
});
