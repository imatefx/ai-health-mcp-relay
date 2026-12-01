// Real-phone e2e: drives a running relay (RELAY_URL + MCP_TOKEN) with a real phone connected, calls every
// phone tool, validates shapes and checks invariants that must hold on real Health Connect data.
// Read-only: it only lists and calls tools. Run with `pnpm e2e:device`.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { Client } from "@modelcontextprotocol/sdk/client/index.js";
import type { z } from "zod";
import { callText, mcpConnect } from "../support/mcp.js";
import * as S from "./schemas.js";

const RELAY_URL = process.env.RELAY_URL;
const MCP_TOKEN = process.env.MCP_TOKEN;
if (!RELAY_URL || !MCP_TOKEN) {
  throw new Error("pnpm e2e:device needs RELAY_URL (e.g. http://localhost:3000) and MCP_TOKEN (the relay's static MCP token) in the environment");
}

const PHONE_TOOLS = [
  "get_health_overview",
  "get_daily_summaries",
  "get_sleep_sessions",
  "get_exercise_sessions",
  "get_heart_rate",
  "get_vitals",
  "get_body_measurements",
  "get_nutrition",
  "get_raw_records",
];

const addDays = (d: string, n: number) => {
  const t = new Date(`${d}T00:00:00Z`);
  t.setUTCDate(t.getUTCDate() + n);
  return t.toISOString().slice(0, 10);
};
const span = (from: string, to: string) => {
  const out: string[] = [];
  for (let d = from; d <= to; d = addDays(d, 1)) out.push(d);
  return out;
};
const minutesBetween = (a: string, b: string) => (Date.parse(b) - Date.parse(a)) / 60_000;

/** Permission-denied tool errors are a legitimate state of a real phone; anything else is a failure. */
const PERMISSION_ERROR = /permission|not granted|denied/i;

let client: Client;
let ov: z.infer<typeof S.overview>;
/** Last complete local day: today's totals change while the suite runs. */
let day: string;

async function call<T extends z.ZodType>(schema: T, tool: string, args: Record<string, unknown> = {}): Promise<z.infer<T> | { denied: string }> {
  const r = await callText(client, tool, args);
  if (r.isError) {
    expect(r.text, `${tool}(${JSON.stringify(args)}) failed`).toMatch(PERMISSION_ERROR);
    return { denied: r.text };
  }
  const parsed = schema.safeParse(JSON.parse(r.text));
  if (!parsed.success) throw new Error(`${tool}(${JSON.stringify(args)}) has an unexpected shape:\n${parsed.error.message}\n${r.text.slice(0, 2000)}`);
  return parsed.data;
}

const isDenied = (r: unknown): r is { denied: string } => typeof r === "object" && r !== null && Object.keys(r).length === 1 && "denied" in r;

async function must<T extends z.ZodType>(schema: T, tool: string, args: Record<string, unknown> = {}): Promise<z.infer<T>> {
  const r = await call(schema, tool, args);
  if (isDenied(r)) throw new Error(`${tool} denied: ${r.denied}`);
  return r;
}

const has = (type: string) => ov.granted.includes(type);

beforeAll(async () => {
  client = await mcpConnect(RELAY_URL, { token: MCP_TOKEN });
  // Fail once, clearly, instead of every test reporting "phone offline".
  const s = S.phoneStatus.parse(JSON.parse((await callText(client, "get_phone_status")).text));
  if (!s.connected) {
    throw new Error(`the phone is not connected to ${RELAY_URL} (last seen ${s.lastSeenAt}); open the app and turn on "Keep connected"`);
  }
  ov = await must(S.overview, "get_health_overview");
  day = addDays(ov.today, -1);
});
afterAll(async () => {
  await client?.close();
});

describe("real phone through the relay", () => {
  it("lists get_phone_status plus all 9 phone tools", async () => {
    const { tools } = await client.listTools();
    expect(tools.map((t) => t.name).sort()).toEqual(["get_phone_status", ...PHONE_TOOLS].sort());
    for (const t of tools) {
      expect(t.inputSchema.type).toBe("object");
      expect(t.annotations?.readOnlyHint).toBe(true);
    }
  });

  it("get_phone_status: the phone is connected and offers 9 tools", async () => {
    const s = await must(S.phoneStatus, "get_phone_status");
    expect(s.connected).toBe(true);
    expect(s.toolCount).toBe(9);
    expect(s.device?.id).toBeTruthy();
    expect(Date.now() - Date.parse(s.lastSeenAt!)).toBeLessThan(5 * 60_000);
    expect(ov.timezone).toBe(s.timezone);
  });

  it("get_health_overview: granted and missing partition the known data types", () => {
    expect(ov.healthConnect).toBe("available");
    const all = ["steps", "distance", "active_calories", "total_calories", "exercise", "sleep", "heart_rate", "resting_heart_rate", "hrv_rmssd", "oxygen_saturation", "blood_pressure", "weight", "body_fat", "height", "nutrition", "hydration"];
    expect([...ov.granted, ...ov.missing].sort()).toEqual([...all].sort());
    expect(ov.granted.filter((g) => ov.missing.includes(g))).toEqual([]);
  });

  it("every phone tool answers its default call with the documented shape", async () => {
    const results: Record<string, unknown> = {
      get_daily_summaries: await call(S.dailySummaries, "get_daily_summaries"),
      get_sleep_sessions: await call(S.sleepSessions, "get_sleep_sessions"),
      get_exercise_sessions: await call(S.exerciseSessions, "get_exercise_sessions"),
      get_heart_rate: await call(S.heartRate, "get_heart_rate"),
      get_vitals: await call(S.vitals, "get_vitals"),
      get_body_measurements: await call(S.bodyMeasurements, "get_body_measurements"),
      get_nutrition: await call(S.nutrition, "get_nutrition"),
      get_raw_records: await call(S.rawRecords, "get_raw_records", { type: "steps", limit: 5 }),
    };
    const summary = Object.fromEntries(Object.entries(results).map(([k, v]) => [k, isDenied(v) ? "permission denied" : "ok"]));
    console.log("[e2e:device] tool results:", summary);
    // Default ranges end today in the phone's timezone.
    if (!isDenied(results.get_daily_summaries)) {
      const daily = S.dailySummaries.parse(results.get_daily_summaries);
      expect(daily.to).toBe(ov.today);
      expect(daily.from).toBe(addDays(ov.today, -6));
      expect(daily.days.map((d) => d.date)).toEqual(span(daily.from, daily.to));
    }
  });

  it("rejects bad arguments with model-facing errors", async () => {
    const bad = await callText(client, "get_daily_summaries", { from: "2026-13-45" });
    expect(bad).toMatchObject({ isError: true });
    expect(bad.text).toMatch(/YYYY-MM-DD/);
    const reversed = await callText(client, "get_daily_summaries", { from: ov.today, to: addDays(ov.today, -3) });
    expect(reversed.isError).toBe(true);
    expect(reversed.text).toMatch(/must not be after/);
    const tooLong = await callText(client, "get_daily_summaries", { from: addDays(ov.today, -100), to: ov.today });
    expect(tooLong.isError).toBe(true);
    expect(tooLong.text).toMatch(/maximum for this tool is 92 days/);
    const hourly = await callText(client, "get_heart_rate", { bucket: "hour", from: addDays(ov.today, -9), to: ov.today });
    expect(hourly.isError).toBe(true);
    expect(hourly.text).toMatch(/maximum for this tool is 7 days/);
  });

  it("get_raw_records honours limit and reports count consistently", async () => {
    if (!has("steps")) return console.log("[e2e:device] skip: no steps permission");
    const r = await must(S.rawRecords, "get_raw_records", { type: "steps", from: addDays(day, -2), to: day, limit: 3 });
    expect(r.type).toBe("steps");
    expect(r.records.length).toBe(r.count);
    expect(r.count).toBeLessThanOrEqual(3);
  });
});

describe("cross-tool invariants on real data", () => {
  it("daily summary totals for a day do not depend on where the range starts (first-bucket regression)", async () => {
    const wide = await must(S.dailySummaries, "get_daily_summaries", { from: addDays(day, -6), to: day });
    const mid = await must(S.dailySummaries, "get_daily_summaries", { from: addDays(day, -2), to: day });
    const single = await must(S.dailySummaries, "get_daily_summaries", { from: day, to: day });
    const pick = (r: z.infer<typeof S.dailySummaries>, d: string) => r.days.find((x) => x.date === d)!;
    const fields = ["steps", "distanceKm", "activeKcal", "totalKcal", "exerciseMinutes", "sleepMinutes", "heartRateMin", "heartRateMax", "hydrationLiters", "foodEnergyKcal"] as const;
    for (const d of span(addDays(day, -2), day)) {
      for (const f of fields) expect(pick(mid, d)[f], `${f} on ${d}: range from ${addDays(day, -2)} vs ${addDays(day, -6)}`).toBe(pick(wide, d)[f]);
    }
    for (const f of fields) expect(single.days[0][f], `${f} on ${day}: single-day range`).toBe(pick(wide, day)[f]);
    if (has("steps")) {
      const withSteps = wide.days.filter((x) => (x.steps ?? 0) > 0).length;
      console.log(`[e2e:device] ${withSteps}/7 days with steps; ${day} steps=${single.days[0].steps}`);
    }
  });

  it("daily sleepMinutes equals the summed asleep minutes of that day's sessions (single-source days, ±1 min)", async () => {
    if (!has("sleep")) return console.log("[e2e:device] skip: no sleep permission");
    const from = addDays(day, -13);
    const daily = await must(S.dailySummaries, "get_daily_summaries", { from, to: day });
    const sleep = await must(S.sleepSessions, "get_sleep_sessions", { from, to: day });
    let checked = 0;
    for (const d of daily.days) {
      const sessions = sleep.sessions.filter((s) => s.date === d.date);
      if (sessions.length === 0) {
        expect(d.sleepMinutes, `no sessions end on ${d.date}, so no sleep total`).toBeNull();
        continue;
      }
      // Overlapping nights from several apps are de-duplicated by the aggregate, so a plain sum only
      // equals it when one app recorded the day.
      if (new Set(sessions.map((s) => s.source)).size > 1) continue;
      const asleep = sessions.reduce((a, s) => a + s.asleepMinutes, 0);
      expect(d.sleepMinutes, `sleepMinutes on ${d.date} vs sessions ${JSON.stringify(sessions)}`).not.toBeNull();
      expect(Math.abs(d.sleepMinutes! - asleep), `sleepMinutes ${d.sleepMinutes} vs asleep ${asleep} on ${d.date}`).toBeLessThanOrEqual(1);
      checked++;
    }
    console.log(`[e2e:device] sleep invariant checked on ${checked} day(s)`);
  });

  it("sleep sessions: dated by end, inBed matches start/end, asleep never exceeds inBed", async () => {
    if (!has("sleep")) return;
    const r = await must(S.sleepSessions, "get_sleep_sessions", { from: addDays(day, -13), to: day });
    for (const s of r.sessions) {
      expect(s.date).toBe(s.end.slice(0, 10));
      expect(s.date >= r.from && s.date <= r.to).toBe(true);
      expect(Math.abs(minutesBetween(s.start, s.end) - s.inBedMinutes)).toBeLessThanOrEqual(1);
      expect(s.asleepMinutes).toBeLessThanOrEqual(s.inBedMinutes);
      if (!s.stagesRecorded) expect(s.asleepMinutes).toBe(s.inBedMinutes);
    }
  });

  it("heart rate: hourly buckets roll up to the daily min/max, which match the daily summary", async () => {
    if (!has("heart_rate")) return console.log("[e2e:device] skip: no heart_rate permission");
    const byDay = await must(S.heartRate, "get_heart_rate", { from: day, to: day });
    const byHour = await must(S.heartRate, "get_heart_rate", { bucket: "hour", from: day, to: day });
    const summary = await must(S.dailySummaries, "get_daily_summaries", { from: day, to: day });
    const d = byDay.heartRate[0] as { date: string; min: number | null; avg: number; max: number | null } | undefined;
    if (!d) {
      expect(byHour.heartRate).toEqual([]);
      return;
    }
    expect(d.date).toBe(day);
    expect(d.min!).toBeLessThanOrEqual(d.avg);
    expect(d.avg).toBeLessThanOrEqual(d.max!);
    const hours = byHour.heartRate as { hour: string; min: number | null; max: number | null }[];
    expect(hours.length).toBeGreaterThan(0);
    expect(hours.every((h) => h.hour.startsWith(day))).toBe(true);
    expect(Math.min(...hours.map((h) => h.min!))).toBe(d.min);
    expect(Math.max(...hours.map((h) => h.max!))).toBe(d.max);
    expect(summary.days[0].heartRateMin).toBe(d.min);
    expect(summary.days[0].heartRateMax).toBe(d.max);
  });

  it("nutrition per-day totals match the daily summary's food energy and hydration", async () => {
    if (!has("nutrition")) return console.log("[e2e:device] skip: no nutrition permission");
    const from = addDays(day, -6);
    const n = await must(S.nutrition, "get_nutrition", { from, to: day });
    const daily = await must(S.dailySummaries, "get_daily_summaries", { from, to: day });
    for (const nd of n.days) {
      const sd = daily.days.find((x) => x.date === nd.date)!;
      expect(sd.foodEnergyKcal, `food energy on ${nd.date}`).toBe(nd.energyKcal);
      if (has("hydration")) expect(sd.hydrationLiters, `hydration on ${nd.date}`).toBe(nd.hydrationLiters);
    }
    for (const m of n.meals) expect(m.date).toBe(m.time.slice(0, 10));
  });

  it("exercise sessions: newest first, inside the range, duration matches start/end", async () => {
    if (!has("exercise")) return console.log("[e2e:device] skip: no exercise permission");
    const r = await must(S.exerciseSessions, "get_exercise_sessions", { from: addDays(day, -29), to: day });
    for (const s of r.sessions) {
      expect(s.date >= r.from && s.date <= r.to).toBe(true);
      expect(s.date).toBe(s.start.slice(0, 10));
      expect(Math.abs(minutesBetween(s.start, s.end) - s.durationMinutes)).toBeLessThanOrEqual(1);
    }
    const starts = r.sessions.map((s) => Date.parse(s.start));
    expect(starts).toEqual([...starts].sort((a, b) => b - a));
  });

  it("vitals and body measurements are plausible and inside the requested range", async () => {
    const from = addDays(day, -29);
    const v = await call(S.vitals, "get_vitals", { from, to: day });
    if (!isDenied(v)) {
      const vv = v;
      for (const bp of vv.bloodPressure ?? []) expect(bp.systolic).toBeGreaterThan(bp.diastolic);
      for (const r of [...(vv.oxygenSaturation ?? []), ...(vv.bloodPressure ?? [])]) expect(r.time.slice(0, 10) >= from && r.time.slice(0, 10) <= day).toBe(true);
    }
    const b = await call(S.bodyMeasurements, "get_body_measurements", { from, to: day });
    if (!isDenied(b)) {
      const bb = b;
      for (const r of [...(bb.weight ?? []), ...(bb.bodyFat ?? []), ...(bb.height ?? [])]) expect(r.time.slice(0, 10) >= from && r.time.slice(0, 10) <= day).toBe(true);
    }
  });
});
