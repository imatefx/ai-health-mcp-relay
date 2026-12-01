// Canned phone behaviour for the docker suite. The manifest is the real 9-tool manifest captured from the
// Android app's ToolRegistry via a live relay (fixtures/manifest.json); results mirror the app's shapes.
import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import type { CallHandler, CallMessage, PhoneToolDef } from "./phone.js";

const here = dirname(fileURLToPath(import.meta.url));
export const MANIFEST: PhoneToolDef[] = JSON.parse(readFileSync(resolve(here, "../fixtures/manifest.json"), "utf8"));

export const TIMEZONE = "Asia/Kolkata";
export const VITALS_DENIED = "Permission for oxygen_saturation and blood_pressure data not granted on the phone";

const str = (v: unknown, fallback: string) => (typeof v === "string" ? v : fallback);

function dates(from: string, to: string): string[] {
  const out: string[] = [];
  for (let d = new Date(`${from}T00:00:00Z`); d <= new Date(`${to}T00:00:00Z`); d.setUTCDate(d.getUTCDate() + 1)) {
    out.push(d.toISOString().slice(0, 10));
  }
  return out;
}

/** Deterministic per-date steps so a test can predict exactly what the phone answered. */
export const stepsFor = (date: string) => 4000 + (Number(date.replaceAll("-", "")) % 997) * 7;

/** Returns the JSON body the app would produce for [call], echoing the arguments it received. */
export function cannedBody(call: CallMessage): unknown {
  const a = call.arguments;
  const from = str(a.from, "2026-11-24");
  const to = str(a.to, "2026-11-30");
  switch (call.tool) {
    case "get_health_overview":
      return {
        today: "2026-11-30",
        timezone: TIMEZONE,
        utcOffset: "+05:30",
        healthConnect: "available",
        granted: ["steps", "sleep", "heart_rate"],
        missing: ["oxygen_saturation", "blood_pressure"],
        backgroundRead: { available: true, granted: true },
        historyRead: { available: true, granted: false },
        notes: "fixture",
      };
    case "get_daily_summaries":
      return {
        from,
        to,
        timezone: TIMEZONE,
        skippedMetrics: [],
        days: dates(from, to).map((date) => ({ date, steps: stepsFor(date), sleepMinutes: 412, dataOrigins: ["com.sec.android.app.shealth"] })),
      };
    case "get_sleep_sessions":
      return {
        from,
        to,
        timezone: TIMEZONE,
        truncated: false,
        sessions: [{ date: to, start: `${from}T23:10+05:30`, end: `${to}T06:52+05:30`, inBedMinutes: 462, asleepMinutes: 412, stagesRecorded: false, source: "com.sec.android.app.shealth" }],
      };
    case "get_heart_rate":
      return { from, to, timezone: TIMEZONE, bucket: str(a.bucket, "day"), skippedMetrics: [], heartRate: [{ date: to, min: 52, avg: 71, max: 148 }], daily: [] };
    default:
      return { from, to, timezone: TIMEZONE, echo: a };
  }
}

/** Default handler: canned bodies, a permission error for get_vitals, and the app's unknown-tool error. */
export const cannedHandler: CallHandler = (call) => {
  if (call.tool === "get_vitals") return { text: VITALS_DENIED, isError: true };
  if (!MANIFEST.some((t) => t.name === call.tool)) return { text: `Unknown tool '${call.tool}'`, isError: true };
  return { text: JSON.stringify(cannedBody(call)) };
};
