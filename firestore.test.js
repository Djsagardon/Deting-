const { initializeTestEnvironment, assertFails, assertSucceeds } = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert");
const fs = require("node:fs");

let testEnv;

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: "demo-no-project",
    firestore: {
      rules: fs.readFileSync("firestore.rules", "utf8"),
      host: "127.0.0.1",
      port: 8085,
    },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

async function seedMatch(uidA, uidB) {
  const matchId = uidA < uidB ? `${uidA}_${uidB}` : `${uidB}_${uidA}`;
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("matches").doc(matchId).set({
      id: matchId,
      user1Id: uidA,
      user2Id: uidB,
      users: [uidA, uidB],
      lastMessage: "It's a match!",
    });
  });
  return matchId;
}

// =============================================================================
// 1. Authentication & Default-Deny Catch-All
// =============================================================================

test("1. Unauthenticated access is denied across all collections", async () => {
  const unauthedDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthedDb.collection("users").doc("userA").get());
  await assertFails(unauthedDb.collection("matches").doc("userA_userB").get());
  await assertFails(unauthedDb.collection("calls").doc("call1").get());
  await assertFails(unauthedDb.collection("broadcasts").doc("b1").get());
  await assertFails(unauthedDb.collection("reports").doc("r1").get());
  await assertFails(unauthedDb.collection("unknown_collection").doc("x").get());
});

test("2. Authenticated users are denied access to unknown collections and server-only /admins", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(userADb.collection("unknown_collection").doc("x").set({ a: 1 }));
  await assertFails(userADb.collection("admins").doc("userA").set({ active: true }));
  await assertFails(userADb.collection("admins").doc("userA").get());
  await assertFails(userADb.collection("admin_stats").doc("daily").get());
});

// =============================================================================
// 2. Users, Onboarding, Presence & Privilege Escalation Prevention
// =============================================================================

test("3. User A can create own profile, update own presence and photos", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertSucceeds(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      role: "user",
      accountStatus: "active",
      isOnline: true,
    })
  );
  await assertSucceeds(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      isOnline: false,
      profilePhotoUrls: ["https://i.ibb.co/1.jpg"],
      totalPhotoCount: 1,
    }, { merge: true })
  );
  const snap = await userADb.collection("users").doc("userA").get();
  assert.strictEqual(snap.data().displayName, "Alice");
  assert.strictEqual(snap.data().isOnline, false);
});

test("4. User A cannot self-assign admin role, premium, verified status, or >5 photos on create", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      role: "admin",
      accountStatus: "active",
    })
  );
  await assertFails(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      isPremium: true,
    })
  );
  await assertFails(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      verificationStatus: "verified",
    })
  );
  await assertFails(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      profilePhotoUrls: ["1", "2", "3", "4", "5", "6"],
    })
  );
});

test("5. User A cannot edit User B's profile or online presence", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("userB").set({
      userId: "userB",
      displayName: "Bob",
      role: "user",
      accountStatus: "active",
      isOnline: true,
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(userADb.collection("users").doc("userB").update({ displayName: "Hacked" }));
  await assertFails(userADb.collection("users").doc("userB").update({ isOnline: false }));
});

test("6. User A cannot escalate role, premium, or unban themselves on update", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      role: "user",
      accountStatus: "active",
      isPremium: false,
    });
    await context.firestore().collection("users").doc("bannedUser").set({
      userId: "bannedUser",
      displayName: "Banned",
      role: "user",
      accountStatus: "banned",
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(userADb.collection("users").doc("userA").update({ role: "admin" }));
  await assertFails(userADb.collection("users").doc("userA").update({ isPremium: true }));

  const bannedDb = testEnv.authenticatedContext("bannedUser").firestore();
  await assertFails(bannedDb.collection("users").doc("bannedUser").update({ accountStatus: "active" }));
  await assertFails(bannedDb.collection("users").doc("bannedUser").update({ bio: "Still active" }));
});

test("7. Admin email check enforces email_verified == true (blocks unverified email spoofing)", async () => {
  const spoofedDb = testEnv.authenticatedContext("spoofUid", {
    email: "ckdbengalhoney@gmail.com",
    email_verified: false,
  }).firestore();
  await assertFails(
    spoofedDb.collection("broadcasts").doc("b1").set({
      broadcastId: "b1",
      adminUid: "spoofUid",
      title: "Fake",
      message: "Spoofed",
      targetAudience: "all",
    })
  );

  const verifiedAdminDb = testEnv.authenticatedContext("realAdminUid", {
    email: "ckdbengalhoney@gmail.com",
    email_verified: true,
  }).firestore();
  await assertSucceeds(
    verifiedAdminDb.collection("broadcasts").doc("b1").set({
      broadcastId: "b1",
      adminUid: "realAdminUid",
      title: "Official",
      message: "Verified admin broadcast",
      targetAudience: "all",
      status: "published",
    })
  );

  // Server-managed /admins/{uid} allowlist grants admin access even when email_verified is absent
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("admins").doc("allowlistedAdmin").set({
      active: true,
    });
  });
  const allowlistedDb = testEnv.authenticatedContext("allowlistedAdmin", {
    email: "ops@bondly.app",
  }).firestore();
  await assertSucceeds(
    allowlistedDb.collection("broadcasts").doc("b2").set({
      broadcastId: "b2",
      adminUid: "allowlistedAdmin",
      title: "Ops Notice",
      message: "Allowlisted admin broadcast",
      targetAudience: "all",
      status: "published",
    })
  );
});

test("8. Legacy user document without userId/role/accountStatus can be backfilled safely by owner", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("legacyUser1").set({
      displayName: "Pre-Update User",
      publicUserId: "BD112233",
    });
  });

  const legacyDb = testEnv.authenticatedContext("legacyUser1").firestore();
  await assertSucceeds(
    legacyDb.collection("users").doc("legacyUser1").set({
      userId: "legacyUser1",
      role: "user",
      accountStatus: "active",
      isOnline: true,
    }, { merge: true })
  );
  // Cannot overwrite already-assigned publicUserId
  await assertFails(
    legacyDb.collection("users").doc("legacyUser1").update({ publicUserId: "BD999999" })
  );
});

// =============================================================================
// 3. Notifications Security (Private Inbox, Anti-Spoofing, Voice/Video Call Fix)
// =============================================================================

test("9. User A cannot read User B's notifications or forge admin/system/unmatched notifications", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("userB").collection("notifications").doc("n1").set({
      id: "n1",
      userId: "userB",
      title: "Alert",
      message: "Private",
      type: "chat",
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(userADb.collection("users").doc("userB").collection("notifications").doc("n1").get());

  // Cannot forge admin_announcement or system
  await assertFails(
    userADb.collection("users").doc("userB").collection("notifications").doc("n2").set({
      id: "n2",
      userId: "userB",
      title: "Fake Admin",
      message: "Click here",
      type: "admin_announcement",
    })
  );
  await assertFails(
    userADb.collection("users").doc("userB").collection("notifications").doc("n3").set({
      id: "n3",
      userId: "userB",
      title: "Fake System",
      message: "Account warning",
      type: "system",
    })
  );

  // Unmatched user cannot spam voice_call or chat notification
  await assertFails(
    userADb.collection("users").doc("userB").collection("notifications").doc("n4").set({
      id: "n4",
      userId: "userB",
      title: "Incoming Call",
      message: "Calling...",
      type: "voice_call",
    })
  );
});

test("10. Matched peer CAN create voice_call/video_call notifications; recipient can only mark read/delivered", async () => {
  await seedMatch("userA", "userB");

  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertSucceeds(
    userADb.collection("users").doc("userB").collection("notifications").doc("callNotif1").set({
      id: "callNotif1",
      userId: "userB",
      title: "Incoming Video Call",
      message: "Alice is calling you...",
      type: "video_call",
      targetId: "call_123",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    })
  );

  const userBDb = testEnv.authenticatedContext("userB").firestore();
  await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("callNotif1").update({
      read: true,
      delivered: true,
      deliveryStatus: "read",
    })
  );
  // Recipient cannot tamper with notification content/type
  await assertFails(
    userBDb.collection("users").doc("userB").collection("notifications").doc("callNotif1").update({
      title: "Tampered Title",
    })
  );
});

test("11. Verified Admin CAN create admin_announcement notification", async () => {
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();
  await assertSucceeds(
    adminDb.collection("users").doc("userB").collection("notifications").doc("adm1").set({
      id: "adm1",
      userId: "userB",
      title: "Official Bondly Announcement",
      message: "Scheduled maintenance tonight",
      type: "admin_announcement",
    })
  );
});

// =============================================================================
// 4. Match Requests & Mutual Match Enforcement
// =============================================================================

test("12. Normal user CANNOT fabricate a match without mutual interest from target user", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(
    userADb.collection("matches").doc("userA_userB").set({
      id: "userA_userB",
      user1Id: "userA",
      user2Id: "userB",
      users: ["userA", "userB"],
      lastMessage: "Fabricated match",
    })
  );
});

test("13. Mutual interest allows creating confirmed match and accepting pending match request", async () => {
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  await assertSucceeds(
    userBDb.collection("match_requests").doc("userB_userA").set({
      id: "userB_userA",
      senderId: "userB",
      receiverId: "userA",
      senderName: "Bob",
      status: "pending",
    })
  );
  // Sender cannot self-accept their own pending request without a match
  await assertFails(
    userBDb.collection("match_requests").doc("userB_userA").update({ status: "accepted" })
  );

  // User A can now create confirmed match and accept Bob's request
  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertSucceeds(
    userADb.collection("matches").doc("userA_userB").set({
      id: "userA_userB",
      user1Id: "userA",
      user2Id: "userB",
      users: ["userA", "userB"],
      lastMessage: "It's a match!",
    })
  );
  await assertSucceeds(
    userADb.collection("match_requests").doc("userB_userA").update({ status: "accepted" })
  );
  // Participants cannot mutate match users array
  await assertFails(
    userADb.collection("matches").doc("userA_userB").update({ users: ["userA", "userC"] })
  );
});

test("14. Blocked users cannot send match requests or create matches", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("blocks").doc("userB_userA").set({
      id: "userB_userA",
      blockerUid: "userB",
      blockedUid: "userA",
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(
    userADb.collection("match_requests").doc("userA_userB").set({
      id: "userA_userB",
      senderId: "userA",
      receiverId: "userB",
      status: "pending",
    })
  );
});

// =============================================================================
// 5. Real-Time Chat Messages & Action-Based Receipts / Deletions
// =============================================================================

test("15. Unmatched User C cannot read or write messages in another match", async () => {
  const matchId = await seedMatch("userA", "userB");
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("matches").doc(matchId).collection("messages").doc("msg1").set({
      id: "msg1",
      matchId,
      senderId: "userA",
      text: "Hi Bob",
      status: "sent",
    });
  });

  const userCDb = testEnv.authenticatedContext("userC").firestore();
  await assertFails(userCDb.collection("matches").doc(matchId).collection("messages").doc("msg1").get());
  await assertFails(
    userCDb.collection("matches").doc(matchId).collection("messages").doc("msg2").set({
      id: "msg2",
      matchId,
      senderId: "userC",
      text: "Intruder",
      status: "sent",
    })
  );
});

test("16. Matched users can chat, mark delivered/seen, deleteForMe, and sender-only deleteForEveryone", async () => {
  const matchId = await seedMatch("userA", "userB");
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  // User A sends message
  await assertSucceeds(
    userADb.collection("matches").doc(matchId).collection("messages").doc("msg1").set({
      id: "msg1",
      matchId,
      senderId: "userA",
      text: "Hey Bob!",
      status: "sent",
      deletedFor: [],
    })
  );

  // User B cannot spoof senderId == userA
  await assertFails(
    userBDb.collection("matches").doc(matchId).collection("messages").doc("msgSpoof").set({
      id: "msgSpoof",
      matchId,
      senderId: "userA",
      text: "Fake Alice",
      status: "sent",
    })
  );

  // Recipient User B marks seen
  await assertSucceeds(
    userBDb.collection("matches").doc(matchId).collection("messages").doc("msg1").update({
      status: "seen",
    })
  );

  // Recipient User B CANNOT rewrite User A's text or deleteForEveryone
  await assertFails(
    userBDb.collection("matches").doc(matchId).collection("messages").doc("msg1").update({
      text: "Rewritten by Bob",
    })
  );
  await assertFails(
    userBDb.collection("matches").doc(matchId).collection("messages").doc("msg1").update({
      deletedForEveryone: true,
      text: "This message was deleted",
    })
  );

  // Recipient User B CAN deleteForMe (append own UID)
  await assertSucceeds(
    userBDb.collection("matches").doc(matchId).collection("messages").doc("msg1").update({
      deletedFor: ["userB"],
    })
  );

  // Sender User A CAN deleteForEveryone
  await assertSucceeds(
    userADb.collection("matches").doc(matchId).collection("messages").doc("msg1").update({
      deletedForEveryone: true,
      text: "This message was deleted",
    })
  );
});

// =============================================================================
// 6. WebRTC Calling & Signaling Security
// =============================================================================

test("17. Unmatched user cannot initiate call; matched user can initiate & exchange SDP/ICE safely", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const userCDb = testEnv.authenticatedContext("userC").firestore();

  // Unmatched call denied
  await assertFails(
    userADb.collection("calls").doc("callUnmatched").set({
      callId: "callUnmatched",
      callerUid: "userA",
      receiverUid: "userB",
      callType: "voice",
      status: "ringing",
    })
  );

  // Seed mutual match
  await seedMatch("userA", "userB");

  // Matched caller initiates ringing call
  await assertSucceeds(
    userADb.collection("calls").doc("call1").set({
      callId: "call1",
      callerUid: "userA",
      receiverUid: "userB",
      callType: "video",
      status: "ringing",
    })
  );

  // Non-participant User C denied read and update
  await assertFails(userCDb.collection("calls").doc("call1").get());
  await assertFails(userCDb.collection("calls").doc("call1").update({ status: "ended" }));

  // Caller sets SDP offer; receiver cannot overwrite offer
  await assertSucceeds(
    userADb.collection("calls").doc("call1").update({ offer: { type: "offer", sdp: "v=0..." } })
  );
  await assertFails(
    userBDb.collection("calls").doc("call1").update({ offer: { type: "offer", sdp: "hijack" } })
  );

  // Caller adds callerCandidate; receiver cannot write callerCandidate
  await assertSucceeds(
    userADb.collection("calls").doc("call1").collection("callerCandidates").doc("c1").set({
      id: "c1",
      sdpMid: "audio",
      sdpMLineIndex: 0,
      sdp: "candidate:1",
    })
  );
  await assertFails(
    userBDb.collection("calls").doc("call1").collection("callerCandidates").doc("c2").set({
      id: "c2",
      sdp: "candidate:spoof",
    })
  );

  // Caller cannot self-accept their own outgoing call
  await assertFails(userADb.collection("calls").doc("call1").update({ status: "accepted" }));

  // Receiver accepts with SDP answer and adds receiverCandidate
  await assertSucceeds(
    userBDb.collection("calls").doc("call1").update({
      answer: { type: "answer", sdp: "v=0..." },
      status: "accepted",
    })
  );
  await assertSucceeds(
    userBDb.collection("calls").doc("call1").collection("receiverCandidates").doc("r1").set({
      id: "r1",
      sdp: "candidate:2",
    })
  );

  // Caller ends call -> terminal state locked (cannot reopen to active/ringing)
  await assertSucceeds(userADb.collection("calls").doc("call1").update({ status: "ended", durationSeconds: 42 }));
  await assertFails(userBDb.collection("calls").doc("call1").update({ status: "active" }));
});

// =============================================================================
// 7. Moderation Reports, Audit Logs & Admin Broadcasts
// =============================================================================

test("18. Reports can be created pending by users, read/updated/deleted strictly by admins", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();

  // Normal user cannot submit pre-resolved report
  await assertFails(
    userADb.collection("reports").doc("repBad").set({
      id: "repBad",
      reporterUid: "userA",
      reportedUid: "userB",
      reason: "Spam",
      status: "resolved",
    })
  );

  // Valid pending report succeeds
  await assertSucceeds(
    userADb.collection("reports").doc("rep1").set({
      id: "rep1",
      reporterUid: "userA",
      reportedUid: "userB",
      reason: "Harassment",
      status: "pending",
    })
  );

  // Non-admins cannot read or modify reports
  await assertFails(userADb.collection("reports").doc("rep1").get());
  await assertFails(userBDb.collection("reports").doc("rep1").get());
  await assertFails(userBDb.collection("reports").doc("rep1").delete());

  // Verified admin can read, review, and delete
  await assertSucceeds(adminDb.collection("reports").doc("rep1").get());
  await assertSucceeds(adminDb.collection("reports").doc("rep1").update({ status: "resolved", adminNotes: "Actioned" }));
  await assertSucceeds(adminDb.collection("reports").doc("rep1").delete());
});

test("19. Admin audit logs are append-only for verified admins and completely hidden from normal users", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();

  await assertFails(
    userADb.collection("admin_audit_logs").doc("log1").set({
      logId: "log1",
      adminUid: "userA",
      action: "FAKE",
    })
  );

  await assertSucceeds(
    adminDb.collection("admin_audit_logs").doc("log1").set({
      logId: "log1",
      adminUid: "adminUser",
      action: "BAN_USER",
      targetUserId: "badUser",
      details: "Policy violation",
    })
  );

  await assertFails(userADb.collection("admin_audit_logs").doc("log1").get());
  // Immutable: even admin cannot alter or delete existing audit logs
  await assertFails(adminDb.collection("admin_audit_logs").doc("log1").update({ action: "EDITED" }));
  await assertFails(adminDb.collection("admin_audit_logs").doc("log1").delete());
});

test("20. Admin broadcasts enforce admin-only writes and targeted-audience read isolation", async () => {
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  // Non-admin denied creating broadcast
  await assertFails(
    userADb.collection("broadcasts").doc("bBad").set({
      broadcastId: "bBad",
      adminUid: "userA",
      title: "Fake Broadcast",
      message: "Scam",
      targetAudience: "all",
    })
  );

  // Admin creates public 'all' broadcast
  await assertSucceeds(
    adminDb.collection("broadcasts").doc("bAll").set({
      broadcastId: "bAll",
      adminUid: "adminUser",
      title: "Welcome to Bondly",
      message: "New update live!",
      targetAudience: "all",
      status: "published",
    })
  );

  // Admin creates targeted 'selected' broadcast for userA ONLY
  await assertSucceeds(
    adminDb.collection("broadcasts").doc("bSelected").set({
      broadcastId: "bSelected",
      adminUid: "adminUser",
      title: "VIP Invite",
      message: "Private invite for Alice",
      targetAudience: "selected",
      targetUserIds: ["userA"],
      status: "published",
    })
  );

  // Admin creates 'draft' broadcast (should not be readable by normal users)
  await assertSucceeds(
    adminDb.collection("broadcasts").doc("bDraft").set({
      broadcastId: "bDraft",
      adminUid: "adminUser",
      title: "Internal Draft",
      message: "Not published yet",
      targetAudience: "all",
      status: "draft",
    })
  );

  // Verify audience isolation
  await assertSucceeds(userADb.collection("broadcasts").doc("bAll").get());
  await assertSucceeds(userBDb.collection("broadcasts").doc("bAll").get());
  await assertSucceeds(userADb.collection("broadcasts").doc("bSelected").get());
  await assertFails(userBDb.collection("broadcasts").doc("bSelected").get());
  await assertFails(userADb.collection("broadcasts").doc("bDraft").get());
  await assertSucceeds(adminDb.collection("broadcasts").doc("bDraft").get());
});
