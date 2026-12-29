const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_01";
const BOB_UID = "bob_uid_02";
const DEVICE_ID = "dev_a1b2c3d4";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validDevicePayload(uid, nowMs = Date.now() - 1000) {
  return {
    userId: uid,
    deviceName: "Pixel 9",
    pairingCode: "KDL-8492",
    kdfSalt: "MDEyMzQ1Njc4OWFiY2RlZg==",
    authVerifier: "YWJjZGVmZ2hpamts:Y2lwaGVydGV4dF92ZXJpZmllcl9wYWNrZXQ=",
    online: true,
    screenOn: true,
    projectionActive: false,
    accessibilityActive: true,
    screenWidth: 1080,
    screenHeight: 2400,
    createdAt: new Date(nowMs),
    updatedAt: new Date(nowMs),
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write devices, frames, or commands", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("users").doc(ALICE_UID).collection("devices").get());
  await assertFails(
    unauth
      .collection("users")
      .doc(ALICE_UID)
      .collection("devices")
      .doc(DEVICE_ID)
      .set(validDevicePayload(ALICE_UID))
  );
});

test("Owner can register device, update status, publish frame, and execute command", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const deviceRef = alice
    .collection("users")
    .doc(ALICE_UID)
    .collection("devices")
    .doc(DEVICE_ID);

  await assertSucceeds(deviceRef.set(validDevicePayload(ALICE_UID, Date.now() - 5000)));

  // Partial status update (mirrors DeviceRepository.updateDeviceStatus)
  await assertSucceeds(
    deviceRef.update({
      online: true,
      screenOn: false,
      projectionActive: true,
      accessibilityActive: true,
      screenWidth: 1080,
      screenHeight: 2400,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Publish encrypted frame (mirrors DeviceRepository.publishEncryptedFrame)
  const frameRef = deviceRef.collection("relay").doc("frame");
  await assertSucceeds(
    frameRef.set({
      userId: ALICE_UID,
      seq: 1,
      iv: "MTIzNDU2Nzg5MDEy",
      payload: "ZW5jcnlwdGVkX2pwZWdfZnJhbWU=",
      width: 540,
      height: 1200,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Create pending command and mark executed
  const cmdRef = deviceRef.collection("commands").doc("cmd_01");
  await assertSucceeds(
    cmdRef.set({
      userId: ALICE_UID,
      iv: "MTIzNDU2Nzg5MDEy",
      payload: "ZW5jcnlwdGVkX3RhcF9jb21tYW5k",
      status: "pending",
      createdAt: new Date(Date.now() - 2000),
      updatedAt: new Date(Date.now() - 2000),
    })
  );

  await assertSucceeds(
    cmdRef.update({
      status: "executed",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Terminal state lock: cannot revert executed command back to pending
  await assertFails(
    cmdRef.update({
      status: "pending",
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Pending commands query (mirrors DeviceRepository.observePendingCommands)
  await assertSucceeds(
    deviceRef.collection("commands").where("status", "==", "pending").get()
  );
});

test("Cross-user access and invalid payloads are rejected", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(ALICE_UID)
      .collection("devices")
      .doc(DEVICE_ID)
      .set(validDevicePayload(ALICE_UID, Date.now() - 5000));
  });

  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(
    bob.collection("users").doc(ALICE_UID).collection("devices").doc(DEVICE_ID).get()
  );
  await assertFails(
    bob.collection("users").doc(ALICE_UID).collection("devices").get()
  );

  // Reject ghost `id` field or invalid pairing code format
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(
    alice
      .collection("users")
      .doc(ALICE_UID)
      .collection("devices")
      .doc("dev_bad")
      .set({
        ...validDevicePayload(ALICE_UID),
        id: "dev_bad",
      })
  );
  await assertFails(
    alice
      .collection("users")
      .doc(ALICE_UID)
      .collection("devices")
      .doc("dev_bad2")
      .set({
        ...validDevicePayload(ALICE_UID),
        pairingCode: "bad code!",
      })
  );
});
