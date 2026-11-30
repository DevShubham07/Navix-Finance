import type { DashTone, DpdBucket } from "@/lib/api/applications";

/** `minDpd` is the bucket's first day past due — what the Collection/Recovery stage is read off. */
export const COLLECTION_BUCKETS: ReadonlyArray<{ bucket: DpdBucket; label: string; minDpd: number }> = [
  { bucket: "UPCOMING", label: "Upcoming", minDpd: 0 },
  { bucket: "T0_T7", label: "1–7 DPD", minDpd: 1 },
  { bucket: "T8_T30", label: "8–30 DPD", minDpd: 8 },
  { bucket: "T30_T60", label: "31–60 DPD", minDpd: 31 },
  { bucket: "T60_T90", label: "61–90 DPD", minDpd: 61 },
  { bucket: "T90_PLUS", label: "90+ DPD", minDpd: 91 },
];

/** One colour per bucket, shared by the overview cards and the working page's bucket switcher. */
export const BUCKET_TONE: Record<DpdBucket, DashTone> = {
  UPCOMING: "sky",
  T0_T7: "amber",
  T8_T30: "orange",
  T30_T60: "red",
  T60_T90: "violet",
  T90_PLUS: "navy",
};

/** Rows per bucket. Takes anything carrying a `bucket` — worklist rows today, cases historically. */
export function collectionBucketCounts(rows: ReadonlyArray<{ bucket: DpdBucket }>): Record<DpdBucket, number> {
  const counts = Object.fromEntries(COLLECTION_BUCKETS.map(({ bucket }) => [bucket, 0])) as Record<DpdBucket, number>;
  for (const item of rows) counts[item.bucket] += 1;
  return counts;
}

export function isDpdBucket(value: string | null): value is DpdBucket {
  return COLLECTION_BUCKETS.some(({ bucket }) => bucket === value);
}
