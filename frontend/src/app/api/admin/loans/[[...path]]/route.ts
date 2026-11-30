import { type NextRequest } from "next/server";
import { getStaffSession } from "@/lib/api/bff-session";
import { proxyToBackend, joinPath, unauthorized, forbidden } from "@/lib/api/bff-proxy";

/**
 * Loan maintenance admin proxy ->
 *   `${backendBaseUrl}/api/admin/loans/${path}${search}`
 * Only the closure-letter backfill is exposed (preview + one batch); the backend enforces ADMIN.
 */

type Ctx = { params: Promise<{ path?: string[] }> };

export async function GET(req: NextRequest, ctx: Ctx) {
  const session = await getStaffSession();
  if (!session) return unauthorized("Staff session required.");
  const { path } = await ctx.params;
  const suffix = joinPath(path);
  if (suffix !== "closure-letters") return forbidden("Unsupported loan maintenance read.");
  return proxyToBackend(req, `/api/admin/loans/${suffix}`, session.token);
}

export async function POST(req: NextRequest, ctx: Ctx) {
  const session = await getStaffSession();
  if (!session) return unauthorized("Staff session required.");
  const { path } = await ctx.params;
  const suffix = joinPath(path);
  if (suffix !== "closure-letters/backfill") return forbidden("Unsupported loan maintenance action.");
  return proxyToBackend(req, `/api/admin/loans/${suffix}`, session.token);
}
