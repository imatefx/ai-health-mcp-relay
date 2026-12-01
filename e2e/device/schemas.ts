// Response shapes of the Android app's tools (apps/android/.../relay/tools/*Tool.kt). Objects are not
// strict so additive fields don't break the suite; types, nullability and formats are.
import { z } from "zod";

export const date = z.string().regex(/^\d{4}-\d{2}-\d{2}$/);
// Fmt.local: local wall time with offset, e.g. 2026-11-30T06:52+05:30.
export const localMinute = z.string().regex(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}[+-]\d{2}:\d{2}$/);
const hourLabel = z.string().regex(/^\d{4}-\d{2}-\d{2}T\d{2}:00$/);
const pkg = z.string().regex(/^[a-zA-Z][\w]*(\.[\w]+)+$/);
const num = z.number().finite();
const nnum = num.nonnegative();
const range = { from: date, to: date, timezone: z.string().min(1) };

export const phoneStatus = z.object({
  connected: z.boolean(),
  lastSeenAt: z.string().datetime().nullable(),
  device: z.object({ id: z.string().min(1), model: z.string().nullish(), appVersion: z.string().nullish() }).nullable(),
  timezone: z.string().nullable(),
  toolCount: z.number().int().nonnegative(),
  deviceChanged: z.object({ at: z.string(), previous: z.string() }).nullable(),
});

export const overview = z.object({
  today: date,
  timezone: z.string().min(1),
  utcOffset: z.string().regex(/^[+-]\d{2}:\d{2}$/),
  healthConnect: z.enum(["available", "not_installed_or_update_required", "unavailable"]),
  granted: z.array(z.string()),
  missing: z.array(z.string()),
  backgroundRead: z.object({ available: z.boolean(), granted: z.boolean() }),
  historyRead: z.object({ available: z.boolean(), granted: z.boolean() }),
  notes: z.string(),
});

export const dailySummaries = z.object({
  ...range,
  skippedMetrics: z.array(z.string()),
  days: z.array(
    z.object({
      date,
      steps: z.number().int().nonnegative().nullable(),
      distanceKm: nnum.nullable(),
      activeKcal: nnum.nullable(),
      totalKcal: nnum.nullable(),
      exerciseMinutes: z.number().int().nonnegative().nullable(),
      sleepMinutes: z.number().int().nonnegative().nullable(),
      heartRateMin: nnum.nullable(),
      heartRateAvg: nnum.nullable(),
      heartRateMax: nnum.nullable(),
      restingHeartRateAvg: nnum.nullable(),
      hydrationLiters: nnum.nullable(),
      foodEnergyKcal: nnum.nullable(),
      dataOrigins: z.array(pkg),
    }),
  ),
});

export const sleepSessions = z.object({
  ...range,
  truncated: z.boolean(),
  sessions: z.array(
    z.object({
      date,
      start: localMinute,
      end: localMinute,
      inBedMinutes: z.number().int().nonnegative(),
      asleepMinutes: z.number().int().nonnegative(),
      stagesRecorded: z.boolean(),
      stageMinutes: z.partialRecord(z.enum(["awake", "sleeping", "out_of_bed", "light", "deep", "rem", "awake_in_bed", "unknown"]), z.number().int().nonnegative()).optional(),
      title: z.string().optional(),
      source: pkg,
    }),
  ),
});

export const exerciseSessions = z.object({
  ...range,
  truncated: z.boolean(),
  skippedMetrics: z.array(z.string()),
  sessions: z.array(
    z.object({
      date,
      exerciseType: z.number().int(),
      exerciseTypeName: z.string().min(1),
      title: z.string().optional(),
      start: localMinute,
      end: localMinute,
      durationMinutes: z.number().int().nonnegative(),
      source: pkg,
      distanceKm: nnum.optional(),
      activeKcal: nnum.optional(),
      heartRateAvg: nnum.optional(),
      heartRateMax: nnum.optional(),
    }),
  ),
  aggregateError: z.string().optional(),
});

const hrRow = { min: nnum.nullable(), avg: nnum, max: nnum.nullable() };
export const heartRate = z.object({
  ...range,
  bucket: z.enum(["day", "hour"]),
  skippedMetrics: z.array(z.string()),
  heartRate: z.array(z.union([z.object({ date, ...hrRow }), z.object({ hour: hourLabel, ...hrRow })])),
  daily: z.array(
    z.object({
      date,
      restingHeartRateAvg: nnum.nullable(),
      hrvRmssdAvgMs: nnum.optional(),
      hrvRmssdMinMs: nnum.optional(),
      hrvRmssdMaxMs: nnum.optional(),
      hrvReadings: z.number().int().positive().optional(),
    }),
  ),
});

const reading = { time: localMinute, source: pkg };
export const vitals = z.object({
  ...range,
  skipped: z.array(z.string()),
  oxygenSaturationTruncated: z.boolean().optional(),
  oxygenSaturation: z.array(z.object({ ...reading, percent: num.min(0).max(100) })).optional(),
  bloodPressureTruncated: z.boolean().optional(),
  bloodPressure: z
    .array(z.object({ ...reading, systolic: nnum, diastolic: nnum, bodyPosition: z.string(), measurementLocation: z.string() }))
    .optional(),
});

export const bodyMeasurements = z.object({
  ...range,
  skipped: z.array(z.string()),
  weightTruncated: z.boolean().optional(),
  weight: z.array(z.object({ ...reading, kg: num.min(1).max(700) })).optional(),
  bodyFatTruncated: z.boolean().optional(),
  bodyFat: z.array(z.object({ ...reading, percent: num.min(0).max(100) })).optional(),
  heightTruncated: z.boolean().optional(),
  height: z.array(z.object({ ...reading, meters: num.min(0.3).max(3) })).optional(),
});

export const nutrition = z.object({
  ...range,
  skippedMetrics: z.array(z.string()),
  days: z.array(
    z.object({
      date,
      energyKcal: nnum.nullable(),
      proteinG: nnum.nullable(),
      fatG: nnum.nullable(),
      carbsG: nnum.nullable(),
      hydrationLiters: nnum.nullable(),
    }),
  ),
  mealsTruncated: z.boolean(),
  meals: z.array(
    z.object({
      date,
      time: localMinute,
      name: z.string().nullable(),
      mealType: z.string(),
      kcal: nnum.nullable(),
      proteinG: nnum.nullable(),
      fatG: nnum.nullable(),
      carbsG: nnum.nullable(),
      source: pkg,
    }),
  ),
});

export const rawRecords = z.object({
  type: z.string(),
  ...range,
  count: z.number().int().nonnegative(),
  truncated: z.boolean(),
  note: z.string().optional(),
  records: z.array(z.record(z.string(), z.unknown())),
});
