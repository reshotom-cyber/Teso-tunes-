const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_creator_123";
const BOB_UID = "bob_listener_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validTrackPayload(uploaderId, overrides = {}) {
  const now = new Date(Date.now() - 1000);
  return {
    uploaderId,
    artistName: "Nova Horizon",
    title: "Midnight Echoes",
    genre: "Electronic",
    description: "Analog synth jam recorded at 120 BPM.",
    durationSeconds: 185,
    fileSizeBytes: 420000,
    mimeType: "audio/mpeg",
    fileExtension: "mp3",
    sourceType: "CLOUD_CHUNKS",
    chunkCount: 1,
    coverStyle: 2,
    downloadCount: 0,
    playCount: 0,
    published: true,
    createdAt: now,
    updatedAt: now,
    ...overrides,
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

test("Unauthenticated user: cannot read or write tracks, chunks, or savedTracks", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("tracks").where("published", "==", true).get());
  await assertFails(
    unauthDb.collection("tracks").doc("track_1").set(validTrackPayload(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("savedTracks").get()
  );
});

test("Creator can publish track and chunks; rejects spoofed uploaderId, @DocumentId id field, or future timestamp", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const trackId = "track_alice_01";

  await assertSucceeds(
    aliceDb.collection("tracks").doc(trackId).set(validTrackPayload(ALICE_UID))
  );

  // Upload chunk aligned with parent track
  await assertSucceeds(
    aliceDb
      .collection("tracks")
      .doc(trackId)
      .collection("chunks")
      .doc("chunk_0")
      .set({
        trackId,
        uploaderId: ALICE_UID,
        published: true,
        chunkIndex: 0,
        data: "UklGRiQAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQAAAAA=",
        createdAt: new Date(Date.now() - 1000),
      })
  );

  // Rejects including @DocumentId `id` field
  await assertFails(
    aliceDb.collection("tracks").doc("track_bad_id").set(
      validTrackPayload(ALICE_UID, { id: "track_bad_id" })
    )
  );

  // Rejects spoofing another uploaderId
  await assertFails(
    aliceDb.collection("tracks").doc("track_spoof").set(
      validTrackPayload(BOB_UID)
    )
  );

  // Rejects future timestamp
  await assertFails(
    aliceDb.collection("tracks").doc("track_future").set(
      validTrackPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })
    )
  );

  // Rejects non-zero initial downloadCount
  await assertFails(
    aliceDb.collection("tracks").doc("track_inflated").set(
      validTrackPayload(ALICE_UID, { downloadCount: 99 })
    )
  );
});

test("Listener can query published tracks, read chunks, increment downloadCount by +1, but cannot hijack or delete", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const trackId = "track_shared_01";

  await assertSucceeds(
    aliceDb.collection("tracks").doc(trackId).set(validTrackPayload(ALICE_UID))
  );
  await assertSucceeds(
    aliceDb
      .collection("tracks")
      .doc(trackId)
      .collection("chunks")
      .doc("chunk_0")
      .set({
        trackId,
        uploaderId: ALICE_UID,
        published: true,
        chunkIndex: 0,
        data: "AAAA",
        createdAt: new Date(Date.now() - 1000),
      })
  );

  // Aligned Discover query succeeds
  await assertSucceeds(
    bobDb.collection("tracks").where("published", "==", true).get()
  );

  // Unfiltered query on top-level collection fails
  await assertFails(bobDb.collection("tracks").get());

  // Aligned chunks list query succeeds
  await assertSucceeds(
    bobDb
      .collection("tracks")
      .doc(trackId)
      .collection("chunks")
      .where("published", "==", true)
      .get()
  );

  // Bob can increment downloadCount by +1
  await assertSucceeds(
    bobDb.collection("tracks").doc(trackId).update({
      downloadCount: 1,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob cannot jump downloadCount by +10 or overwrite title or delete
  await assertFails(
    bobDb.collection("tracks").doc(trackId).update({
      downloadCount: 11,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bobDb.collection("tracks").doc(trackId).update({
      title: "Hijacked Track",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(bobDb.collection("tracks").doc(trackId).delete());

  // Bob cannot upload chunks to Alice's track
  await assertFails(
    bobDb
      .collection("tracks")
      .doc(trackId)
      .collection("chunks")
      .doc("chunk_1")
      .set({
        trackId,
        uploaderId: BOB_UID,
        published: true,
        chunkIndex: 1,
        data: "BBBB",
        createdAt: new Date(Date.now() - 500),
      })
  );
});

test("Creator can update own track metadata and delete track; savedTracks is isolated per user", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const trackId = "track_owner_01";

  await assertSucceeds(
    aliceDb.collection("tracks").doc(trackId).set(validTrackPayload(ALICE_UID))
  );

  // Creator partial update succeeds
  await assertSucceeds(
    aliceDb.collection("tracks").doc(trackId).update({
      title: "Midnight Echoes (Remastered)",
      genre: "Synthwave",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Rejects immutable createdAt change
  await assertFails(
    aliceDb.collection("tracks").doc(trackId).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob saves track to his personal savedTracks library
  const now = new Date(Date.now() - 1000);
  await assertSucceeds(
    bobDb
      .collection("users")
      .doc(BOB_UID)
      .collection("savedTracks")
      .doc(trackId)
      .set({
        trackId,
        title: "Midnight Echoes (Remastered)",
        artistName: "Nova Horizon",
        genre: "Synthwave",
        fileExtension: "mp3",
        fileSizeBytes: 420000,
        durationSeconds: 185,
        coverStyle: 2,
        localFileName: "Midnight_Echoes.mp3",
        createdAt: now,
        updatedAt: now,
      })
  );

  // Bob can list his savedTracks; Alice cannot read Bob's savedTracks
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("savedTracks").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("savedTracks").get()
  );

  // Alice can delete her track
  await assertSucceeds(aliceDb.collection("tracks").doc(trackId).delete());
});
