const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE = "alice_artist_1";
const BOB = "bob_artist_2";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: { rules, host: emulatorHost, port: emulatorPort },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

function sampleProfile(uid, ts) {
  return {
    userId: uid,
    displayName: "InkTrace Artist",
    planTier: "free",
    units: "cm",
    retentionDays: 365,
    calibrationFactor: 1.0,
    lastCalibratedAtMs: 0,
    stylusSmoothing: 45,
    onboardingDone: false,
    createdAt: ts,
    updatedAt: ts,
  };
}

function sampleStencil(uid, ts) {
  return {
    userId: uid,
    title: "German Shepherd Outline",
    style: "outline",
    physicalWidthMm: 120.0,
    physicalHeightMm: 150.0,
    dpi: 300,
    lineThickness: 2,
    shadingStrength: 55,
    hatchDensity: 60,
    seed: 42,
    modelVersion: "inktrace-cv-2.1",
    warpPreset: "flat",
    warpBend: 0.0,
    tags: ["outline", "pet"],
    localFileName: "stencil_123.png",
    sourceFileName: "source_123.png",
    syncVersion: 1,
    createdAt: ts,
    updatedAt: ts,
  };
}

test("Unauthenticated users cannot read or write any user path", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  const ts = new Date(Date.now() - 1000);
  await assertFails(unauth.collection("users").doc(ALICE).get());
  await assertFails(unauth.collection("users").doc(ALICE).set(sampleProfile(ALICE, ts)));
  await assertFails(unauth.collection("users").doc(ALICE).collection("stencils").get());
});

test("Owner can create, read, and partially update own profile and stencils", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const ts = new Date(Date.now() - 5000);

  await assertSucceeds(aliceDb.collection("users").doc(ALICE).set(sampleProfile(ALICE, ts)));
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE).update({
      calibrationFactor: 1.014,
      lastCalibratedAtMs: Date.now() - 1000,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE).collection("stencils").doc("st_001").set(sampleStencil(ALICE, ts))
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE).collection("stencils").orderBy("updatedAt", "desc").get()
  );

  // Reject future timestamp tampering
  await assertFails(
    aliceDb.collection("users").doc(ALICE).update({
      units: "in",
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Reject extra @DocumentId 'id' field
  await assertFails(
    aliceDb.collection("users").doc(ALICE).collection("stencils").doc("st_002").set({
      ...sampleStencil(ALICE, ts),
      id: "st_002",
    })
  );
});

test("Cross-user access is strictly denied", async () => {
  const ts = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(BOB).set(sampleProfile(BOB, ts));
    await ctx.firestore().collection("users").doc(BOB).collection("stencils").doc("bob_s1").set(sampleStencil(BOB, ts));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB).get());
  await assertFails(aliceDb.collection("users").doc(BOB).collection("stencils").get());
  await assertFails(aliceDb.collection("users").doc(BOB).collection("stencils").doc("bob_s1").delete());
});

test("Credit ledger is strictly append-only (no update or delete)", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const ts = new Date(Date.now() - 2000);
  const entryRef = aliceDb.collection("users").doc(ALICE).collection("credit_ledger").doc("grant_welcome_1");

  await assertSucceeds(
    entryRef.set({
      userId: ALICE,
      entryType: "grant",
      amount: 3,
      idempotencyKey: "grant_welcome_1",
      reason: "Welcome trial credits",
      createdAt: ts,
    })
  );
  await assertFails(entryRef.update({ amount: 999 }));
  await assertFails(entryRef.delete());
});

test("Appeals must start pending and billing tickets enforce <5 credits used", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const ts = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE).collection("appeals").doc("ap_1").set({
      userId: ALICE,
      sourceLabel: "Client sketch",
      reason: "I drew this original tattoo flash.",
      status: "pending",
      createdAt: ts,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE).collection("appeals").doc("ap_2").set({
      userId: ALICE,
      sourceLabel: "Client sketch",
      reason: "Attempting self-approval.",
      status: "approved",
      createdAt: ts,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE).collection("billing_tickets").doc("mb_1").set({
      userId: ALICE,
      planTier: "hobby",
      creditsUsed: 2,
      reason: "Testing refund policy",
      status: "pending",
      createdAt: ts,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE).collection("billing_tickets").doc("mb_2").set({
      userId: ALICE,
      planTier: "hobby",
      creditsUsed: 5,
      reason: "Over limit",
      status: "pending",
      createdAt: ts,
    })
  );
});
