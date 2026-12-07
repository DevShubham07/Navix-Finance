"use client";

import * as React from "react";
import { useRouter } from "next/navigation";
import { DigiLockerStep } from "@/components/borrower/digilocker-step";
import { useOnboarding } from "@/lib/onboarding";

/** Mandatory intake step (no skip): DigiLocker, or the manual Aadhaar upload inside it. */
export default function SignupDigiLockerPage() {
  const router = useRouter();
  const { mounted, appId } = useOnboarding();
  React.useEffect(() => {
    if (mounted && appId == null) router.replace("/signup/start");
  }, [mounted, appId, router]);
  return <DigiLockerStep mode="intake" appId={appId} />;
}
