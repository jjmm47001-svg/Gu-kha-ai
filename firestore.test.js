const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_123";
const BOB_UID = "bob_uid_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated users are denied across all collections", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(unauth.collection("users").doc(ALICE_UID).collection("threads").get());
  await assertFails(unauth.collection("users").doc(ALICE_UID).collection("creations").get());
  await assertFails(
    unauth.collection("users").doc(ALICE_UID).collection("creations").doc("c_1").set({
      userId: ALICE_UID,
      kind: "image",
      prompt: "Sunset",
      modelId: "gemini-nano-banana-3",
      summary: "Generated 1K",
      aspectRatio: "1:1",
      resolution: "1K",
      status: "completed",
      createdAt: new Date(Date.now() - 1000),
    })
  );
});

test("User profile create, partial update, and cross-user isolation", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      preferredModel: "gemini-4-carbon",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Partial update allowed keys
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID).update({
      preferredModel: "gemini-4-neon",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject ghost field & immutable createdAt mutation
  await assertFails(
    alice.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    alice.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Cross-user access denied
  await assertFails(bob.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bob.collection("users").doc(ALICE_UID).update({
      displayName: "Hijacked",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Threads and messages enforce ownership, parent existence, and immutability", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Orphaned message without parent thread must fail
  await assertFails(
    alice.collection("users").doc(ALICE_UID)
      .collection("threads").doc("t_missing")
      .collection("messages").doc("m_1").set({
        userId: ALICE_UID,
        role: "user",
        text: "Hello",
        modelUsed: "gemini-4-carbon",
        groundingSources: [],
        createdAt: now,
      })
  );

  // Create thread
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID)
      .collection("threads").doc("t_1").set({
        userId: ALICE_UID,
        title: "Architecture Brainstorm",
        modelId: "gemini-4-carbon",
        roleName: "Deep Architect",
        systemPrompt: "Reason step by step.",
        messageCount: 0,
        lastPreview: "",
        createdAt: now,
        updatedAt: now,
      })
  );

  // Reject @DocumentId 'id' leak inside payload
  await assertFails(
    alice.collection("users").doc(ALICE_UID)
      .collection("threads").doc("t_2").set({
        id: "t_2",
        userId: ALICE_UID,
        title: "Bad thread",
        modelId: "gemini-4-carbon",
        roleName: "Assistant",
        systemPrompt: "",
        messageCount: 0,
        lastPreview: "",
        createdAt: now,
        updatedAt: now,
      })
  );

  // Create valid message under existing thread
  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID)
      .collection("threads").doc("t_1")
      .collection("messages").doc("m_1").set({
        userId: ALICE_UID,
        role: "model",
        text: "Here is a structured architecture.",
        modelUsed: "gemini-4-carbon",
        groundingSources: ["https://developer.android.com"],
        createdAt: now,
      })
  );

  // Messages are immutable
  await assertFails(
    alice.collection("users").doc(ALICE_UID)
      .collection("threads").doc("t_1")
      .collection("messages").doc("m_1").update({
        text: "Tampered",
      })
  );

  // Bob cannot list or read Alice's threads or messages
  await assertFails(bob.collection("users").doc(ALICE_UID).collection("threads").get());
  await assertFails(
    bob.collection("users").doc(ALICE_UID)
      .collection("threads").doc("t_1")
      .collection("messages").get()
  );
});

test("Creations enforce schema, status bounds, and terminal failure lock", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID)
      .collection("creations").doc("cr_1").set({
        userId: ALICE_UID,
        kind: "video",
        prompt: "Neon city rain at night",
        modelId: "gemini-omni-1.2-flash",
        summary: "Pending render",
        aspectRatio: "16:9",
        resolution: "",
        status: "pending",
        createdAt: now,
      })
  );

  await assertSucceeds(
    alice.collection("users").doc(ALICE_UID)
      .collection("creations").doc("cr_1").update({
        status: "failed",
        summary: "Quota exceeded",
      })
  );

  // Locked once failed
  await assertFails(
    alice.collection("users").doc(ALICE_UID)
      .collection("creations").doc("cr_1").update({
        status: "completed",
      })
  );

  // Reject future timestamp
  await assertFails(
    alice.collection("users").doc(ALICE_UID)
      .collection("creations").doc("cr_2").set({
        userId: ALICE_UID,
        kind: "image",
        prompt: "Mountains",
        modelId: "gemini-nano-banana-3",
        summary: "4K image",
        aspectRatio: "16:9",
        resolution: "4K",
        status: "completed",
        createdAt: new Date(Date.now() + 60000),
      })
  );

  // Cross-user creation list denied
  await assertFails(bob.collection("users").doc(ALICE_UID).collection("creations").get());
});
