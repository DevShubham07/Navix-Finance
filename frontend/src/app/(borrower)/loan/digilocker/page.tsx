"use client";

import { DigiLockerStep } from "@/components/borrower/digilocker-step";
import { useOffer } from "@/lib/offer";

export default function LoanDigiLockerPage() {
  const { appId } = useOffer();
  return <DigiLockerStep mode="offer" appId={appId} />;
}
