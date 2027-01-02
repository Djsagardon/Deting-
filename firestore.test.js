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

test("2. Authenticated users are denied access to unknown collections, /admins writes/lists, and /admin_stats", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("admins").doc("otherAdmin").set({
      active: true,
      role: "super_admin",
    });
  });
  const userADb = testEnv.authenticatedContext("userA").firestore();
  await assertFails(userADb.collection("unknown_collection").doc("x").set({ a: 1 }));
  await assertFails(userADb.collection("admins").doc("userA").set({ active: true }));
  // Owner can get own /admins/{uid} (returns non-existent for regular users) for Spark role discovery
  const ownAdminSnap = await assertSucceeds(userADb.collection("admins").doc("userA").get());
  assert.strictEqual(ownAdminSnap.exists, false);
  // Cannot read other admins or list /admins collection
  await assertFails(userADb.collection("admins").doc("otherAdmin").get());
  await assertFails(userADb.collection("admins").get());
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

test("7. Email-only admin access is denied; only custom claims or active /admins/{uid} docs grant admin access", async () => {
  // Even a verified email matching the former hardcoded email is DENIED without trusted claim or /admins/{uid}
  const emailOnlyDb = testEnv.authenticatedContext("emailOnlyUid", {
    email: "ckdbengalhoney@gmail.com",
    email_verified: true,
  }).firestore();
  await assertFails(
    emailOnlyDb.collection("broadcasts").doc("b0").set({
      broadcastId: "b0",
      adminUid: "emailOnlyUid",
      title: "Email Only",
      message: "Should be blocked without /admins doc or custom claim",
      targetAudience: "all",
      status: "published",
    })
  );

  // Trusted custom claim (role: "super_admin") grants admin access
  const claimAdminDb = testEnv.authenticatedContext("claimAdminUid", {
    role: "super_admin",
  }).firestore();
  await assertSucceeds(
    claimAdminDb.collection("broadcasts").doc("b1").set({
      broadcastId: "b1",
      adminUid: "claimAdminUid",
      title: "Official",
      message: "Claim-verified super_admin broadcast",
      targetAudience: "all",
      status: "published",
    })
  );

  // Server/Console-managed active /admins/{uid} allowlist grants admin access (legacy missing role defaults to super_admin)
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("admins").doc("allowlistedAdmin").set({
      active: true,
    });
    await context.firestore().collection("admins").doc("revokedAdmin").set({
      active: false,
      role: "super_admin",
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

  // Revoked /admins/{uid} (active == false) is strictly DENIED
  const revokedDb = testEnv.authenticatedContext("revokedAdmin").firestore();
  await assertFails(
    revokedDb.collection("broadcasts").doc("b3").set({
      broadcastId: "b3",
      adminUid: "revokedAdmin",
      title: "Revoked",
      message: "Should fail",
      targetAudience: "all",
      status: "published",
    })
  );
  await assertFails(revokedDb.collection("admins").get());
  // Super admin can list /admins
  await assertSucceeds(allowlistedDb.collection("admins").get());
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

test("16. Matched participants can send valid messages (no impersonation/blocked/spoofed status); recipient can mark seen, deleteForMe, and sender-only deleteForEveryone", async () => {
  const matchId = await seedMatch("userA", "userB");
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  // Impersonation (userA sending as userB) MUST fail
  await assertFails(
    userADb.collection("matches").doc(matchId).collection("messages").doc("msgSpoof").set({
      id: "msgSpoof",
      matchId,
      senderId: "userB",
      text: "Impersonated",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );

  // Spoofing initial seen status or pre-deleted message MUST fail
  await assertFails(
    userADb.collection("matches").doc(matchId).collection("messages").doc("msgBadStatus").set({
      id: "msgBadStatus",
      matchId,
      senderId: "userA",
      text: "Pre-seen",
      status: "seen",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );

  // Valid message from matched participant userA succeeds
  await assertSucceeds(
    userADb.collection("matches").doc(matchId).collection("messages").doc("msg1").set({
      id: "msg1",
      matchId,
      senderId: "userA",
      text: "Hey Bob!",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
      localTimestamp: Date.now(),
    })
  );

  // Both participants can read
  await assertSucceeds(userADb.collection("matches").doc(matchId).collection("messages").doc("msg1").get());
  await assertSucceeds(userBDb.collection("matches").doc(matchId).collection("messages").doc("msg1").get());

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

// =============================================================================
// 8. Member ID Atomic Uniqueness, Private Data Isolation & Server Quotas
// =============================================================================

test("21. Atomic Member ID allocation succeeds once; blocks arbitrary self-assignment, hoarding, and collisions", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  // User A CANNOT write an arbitrary unreserved memberId directly onto /users/userA
  await assertFails(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      memberId: "BD654321",
      publicUserId: "BD654321",
      displayName: "Alice",
    })
  );

  // User A CANNOT reserve /member_ids/BD123456 without atomically binding /users/userA
  await assertFails(
    userADb.collection("member_ids").doc("BD123456").set({
      memberId: "BD123456",
      userId: "userA",
    })
  );

  // User A CAN atomically reserve /member_ids/BD123456 + /public_user_index/BD123456 + /users/userA in one batch
  const batchA = userADb.batch();
  batchA.set(userADb.collection("member_ids").doc("BD123456"), {
    memberId: "BD123456",
    userId: "userA",
  });
  batchA.set(userADb.collection("public_user_index").doc("BD123456"), {
    memberId: "BD123456",
    publicUserId: "BD123456",
    userId: "userA",
  });
  batchA.set(
    userADb.collection("users").doc("userA"),
    {
      userId: "userA",
      memberId: "BD123456",
      publicUserId: "BD123456",
    },
    { merge: true }
  );
  await assertSucceeds(batchA.commit());

  // User A CANNOT hoard a second Member ID after already owning BD123456
  const hoardBatch = userADb.batch();
  hoardBatch.set(userADb.collection("member_ids").doc("BD999888"), {
    memberId: "BD999888",
    userId: "userA",
  });
  hoardBatch.set(
    userADb.collection("users").doc("userA"),
    {
      userId: "userA",
      memberId: "BD999888",
      publicUserId: "BD999888",
    },
    { merge: true }
  );
  await assertFails(hoardBatch.commit());

  // User A CANNOT mutate or clear their assigned memberId
  await assertFails(
    userADb.collection("users").doc("userA").update({ memberId: "BD777777" })
  );

  // User B CANNOT claim User A's already-reserved BD123456
  const collideBatch = userBDb.batch();
  collideBatch.set(userBDb.collection("member_ids").doc("BD123456"), {
    memberId: "BD123456",
    userId: "userB",
  });
  collideBatch.set(
    userBDb.collection("users").doc("userB"),
    {
      userId: "userB",
      memberId: "BD123456",
      publicUserId: "BD123456",
    },
    { merge: true }
  );
  await assertFails(collideBatch.commit());

  // User A CAN complete a full onboarding profile (all 20+ fields) right after Member ID allocation
  await assertSucceeds(
    userADb.collection("users").doc("userA").set(
      {
        userId: "userA",
        memberId: "BD123456",
        publicUserId: "BD123456",
        displayName: "Alice Updated",
        dob: "1998-06-15",
        age: 27,
        bio: "Hello Bondly — verified full profile write",
        gender: "Woman",
        interests: ["Music", "Travel", "Coffee"],
        city: "Kolkata",
        state: "West Bengal",
        maskedMobileNumber: "******4321",
        isMobileVerified: false,
        mobileConfirmationStatus: "in_app_confirmed",
        profilePhotoUrls: [
          "https://i.ibb.co/1/p1.jpg",
          "https://i.ibb.co/2/p2.jpg",
          "https://i.ibb.co/3/p3.jpg",
          "https://i.ibb.co/4/p4.jpg",
          "https://i.ibb.co/5/p5.jpg",
        ],
        totalPhotoCount: 5,
        datingPreference: "Long-term",
        rulesAccepted: true,
        profileCompleted: true,
        verificationStatus: "unverified",
        accountStatus: "active",
        allowCallsFrom: "matches",
        showOnlineStatus: true,
        isOnline: true,
        isPremium: false,
        userLevel: 1,
        activeDaysCount: 1,
        lastActiveDate: "2026-12-05",
        role: "user",
      },
      { merge: true }
    )
  );
});

test("22. Legacy user with publicUserId can safely sync memberId without losing account access", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("legacySync").set({
      userId: "legacySync",
      displayName: "Legacy Member",
      publicUserId: "BD223344",
      role: "user",
      accountStatus: "active",
    });
  });

  const legacyDb = testEnv.authenticatedContext("legacySync").firestore();
  await assertSucceeds(
    legacyDb.collection("users").doc("legacySync").set(
      {
        memberId: "BD223344",
        publicUserId: "BD223344",
      },
      { merge: true }
    )
  );
});

test("23. Private /users/{otherUid} reads are blocked; /public_profiles rejects private fields", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("userB").set({
      userId: "userB",
      displayName: "Bob",
      maskedMobileNumber: "9876543210",
      dob: "01/01/1998",
      role: "user",
      accountStatus: "active",
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();

  await assertFails(userADb.collection("users").doc("userB").get());
  await assertSucceeds(userBDb.collection("users").doc("userB").get());
  await assertSucceeds(adminDb.collection("users").doc("userB").get());

  // Public profiles must reject private fields
  await assertFails(
    userBDb.collection("public_profiles").doc("userB").set({
      userId: "userB",
      displayName: "Bob",
      maskedMobileNumber: "9876543210",
    })
  );
  await assertSucceeds(
    userBDb.collection("public_profiles").doc("userB").set({
      userId: "userB",
      displayName: "Bob",
      gender: "Man",
      age: 26,
      profileCompleted: true,
    })
  );
  await assertSucceeds(userADb.collection("public_profiles").doc("userB").get());
});

test("24. Server-managed daily_usage and discover_history are read-only for owner and write-denied for clients", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("userA").collection("daily_usage").doc("2026-05-01").set({
      dateKey: "2026-05-01",
      messagesSentCount: 12,
      callsConnectedCount: 1,
    });
    await context.firestore().collection("users").doc("userA").collection("discover_history").doc("userB").set({
      targetUid: "userB",
      shownCount: 1,
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  await assertSucceeds(userADb.collection("users").doc("userA").collection("daily_usage").doc("2026-05-01").get());
  await assertFails(userBDb.collection("users").doc("userA").collection("daily_usage").doc("2026-05-01").get());
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc("2026-05-01").set({ messagesSentCount: 0 })
  );

  await assertSucceeds(userADb.collection("users").doc("userA").collection("discover_history").doc("userB").get());
  await assertFails(
    userADb.collection("users").doc("userA").collection("discover_history").doc("userB").delete()
  );
});

test("25. match_rejected notification requires an existing rejected match_request; call create denies pre-consumed quota", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  // Without a rejected match_request, userB cannot send match_rejected notification to userA
  await assertFails(
    userBDb.collection("users").doc("userA").collection("notifications").doc("rej1").set({
      id: "rej1",
      userId: "userA",
      title: "Match Request Declined",
      message: "Your match request was declined by the user.",
      type: "match_rejected",
    })
  );

  // Seed rejected request from userA -> userB
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("match_requests").doc("userA_userB").set({
      id: "userA_userB",
      senderId: "userA",
      receiverId: "userB",
      status: "rejected",
    });
  });

  await assertSucceeds(
    userBDb.collection("users").doc("userA").collection("notifications").doc("rej1").set({
      id: "rej1",
      userId: "userA",
      title: "Match Request Declined",
      message: "Your match request was declined by the user.",
      type: "match_rejected",
    })
  );

  // Call creation denies setting quotaConsumed or callConnected = true on client
  await seedMatch("userA", "userB");
  await assertFails(
    userADb.collection("calls").doc("callTamper").set({
      callId: "callTamper",
      callerUid: "userA",
      receiverUid: "userB",
      callType: "voice",
      status: "ringing",
      quotaConsumed: true,
    })
  );
});

test("26. Concurrent registrations racing for the same Member ID produce strictly 1 winner and block public_user_index squatting", async () => {
  const userADb = testEnv.authenticatedContext("raceUserA").firestore();
  const userBDb = testEnv.authenticatedContext("raceUserB").firestore();

  // User A cannot squat /public_user_index/BD777888 without owning it on /users/raceUserA
  await assertFails(
    userADb.collection("public_user_index").doc("BD777888").set({
      memberId: "BD777888",
      publicUserId: "BD777888",
      userId: "raceUserA",
      displayName: "Squatter",
    })
  );

  const attemptClaim = async (db, uid) => {
    const batch = db.batch();
    batch.set(db.collection("member_ids").doc("BD777888"), {
      memberId: "BD777888",
      userId: uid,
    });
    batch.set(db.collection("public_user_index").doc("BD777888"), {
      memberId: "BD777888",
      publicUserId: "BD777888",
      userId: uid,
    });
    batch.set(
      db.collection("users").doc(uid),
      {
        userId: uid,
        memberId: "BD777888",
        publicUserId: "BD777888",
        role: "user",
        accountStatus: "active",
        profileCompleted: false,
      },
      { merge: true }
    );
    await batch.commit();
  };

  const results = await Promise.allSettled([
    attemptClaim(userADb, "raceUserA"),
    attemptClaim(userBDb, "raceUserB"),
  ]);

  const fulfilledCount = results.filter((r) => r.status === "fulfilled").length;
  const rejectedCount = results.filter((r) => r.status === "rejected").length;
  assert.strictEqual(fulfilledCount, 1, "Exactly one concurrent user must win the Member ID");
  assert.strictEqual(rejectedCount, 1, "Second concurrent user must be rejected without duplicate ID");
});

test("27. Interrupted registration recovers cleanly without regenerating Member ID and is visible to Admin Dashboard", async () => {
  const userDb = testEnv.authenticatedContext("recoverUser").firestore();
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();

  // Step A: Initial atomic Member ID allocation succeeds, then registration is interrupted before full profile save
  const allocBatch = userDb.batch();
  allocBatch.set(userDb.collection("member_ids").doc("BD884422"), {
    memberId: "BD884422",
    userId: "recoverUser",
  });
  allocBatch.set(userDb.collection("public_user_index").doc("BD884422"), {
    memberId: "BD884422",
    publicUserId: "BD884422",
    userId: "recoverUser",
  });
  allocBatch.set(
    userDb.collection("users").doc("recoverUser"),
    {
      userId: "recoverUser",
      memberId: "BD884422",
      publicUserId: "BD884422",
      role: "user",
      accountStatus: "active",
      profileCompleted: false,
      createdAt: new Date(),
    },
    { merge: true }
  );
  await assertSucceeds(allocBatch.commit());

  // Step B: User retries full profile completion preserving the exact same Member ID (no regeneration)
  await assertSucceeds(
    userDb.collection("users").doc("recoverUser").set(
      {
        userId: "recoverUser",
        memberId: "BD884422",
        publicUserId: "BD884422",
        displayName: "Meera Kapoor",
        age: 25,
        gender: "Woman",
        city: "Mumbai",
        state: "Maharashtra",
        bio: "Music, books, and travel",
        interests: ["Music", "Books", "Travel"],
        profilePhotoUrls: [
          "https://i.ibb.co/1/m1.jpg",
          "https://i.ibb.co/2/m2.jpg",
          "https://i.ibb.co/3/m3.jpg",
          "https://i.ibb.co/4/m4.jpg",
          "https://i.ibb.co/5/m5.jpg",
        ],
        totalPhotoCount: 5,
        rulesAccepted: true,
        profileCompleted: true,
        role: "user",
        accountStatus: "active",
      },
      { merge: true }
    )
  );

  // Step C: Public profile & Member ID search index sync cleanly
  await assertSucceeds(
    userDb.collection("public_profiles").doc("recoverUser").set(
      {
        userId: "recoverUser",
        memberId: "BD884422",
        publicUserId: "BD884422",
        displayName: "Meera Kapoor",
        age: 25,
        gender: "Woman",
        profilePhotoUrls: [
          "https://i.ibb.co/1/m1.jpg",
          "https://i.ibb.co/2/m2.jpg",
          "https://i.ibb.co/3/m3.jpg",
          "https://i.ibb.co/4/m4.jpg",
          "https://i.ibb.co/5/m5.jpg",
        ],
        totalPhotoCount: 5,
        profileCompleted: true,
      },
      { merge: true }
    )
  );
  await assertSucceeds(
    userDb.collection("public_user_index").doc("BD884422").set(
      {
        userId: "recoverUser",
        memberId: "BD884422",
        publicUserId: "BD884422",
        displayName: "Meera Kapoor",
        photoUrl: "https://i.ibb.co/1/m1.jpg",
      },
      { merge: true }
    )
  );

  // Step D: Verified Admin Dashboard query retrieves the newly registered user with valid Member ID
  const adminListSnap = await assertSucceeds(
    adminDb.collection("users").orderBy("createdAt", "desc").limit(20).get()
  );
  const foundDoc = adminListSnap.docs.find((d) => d.id === "recoverUser");
  assert.ok(foundDoc, "Admin Dashboard must retrieve newly registered user");
  assert.strictEqual(foundDoc.data().memberId, "BD884422");
  assert.strictEqual(foundDoc.data().profileCompleted, true);
  assert.strictEqual(foundDoc.data().profilePhotoUrls.length, 5);
});

// =============================================================================
// 11. Full End-to-End Discover, Match Request -> Notification -> Accept/Reject -> Chat
// =============================================================================

test("29. Full match request -> notification delivery -> accept when acceptor UID > sender UID -> mutual match & bidirectional chat", async () => {
  // Note: "userA" < "userB" lexicographically!
  // userA sends request to userB; userB accepts (acceptor UID > sender UID — previously failed 50% of pairs!).
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const userCDb = testEnv.authenticatedContext("userC").firestore();

  // 1) userA creates pending match_request to userB
  await assertSucceeds(
    userADb.collection("match_requests").doc("userA_userB").set({
      id: "userA_userB",
      senderId: "userA",
      receiverId: "userB",
      senderName: "Alice",
      status: "pending",
    })
  );

  // 2) userA creates persistent match_request notification for userB with actionStatus = 'pending'
  await assertSucceeds(
    userADb.collection("users").doc("userB").collection("notifications").doc("reqNotif1").set({
      id: "reqNotif1",
      userId: "userB",
      title: "New Match Request",
      message: "Alice sent you a match request.",
      type: "match_request",
      targetId: "userA",
      senderName: "Alice",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
      actionStatus: "pending",
    })
  );

  // 3) Recipient userB reads the persistent notification; unmatched userC CANNOT read it
  const notifSnap = await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("reqNotif1").get()
  );
  assert.strictEqual(notifSnap.data().message, "Alice sent you a match request.");
  assert.strictEqual(notifSnap.data().actionStatus, "pending");
  await assertFails(
    userCDb.collection("users").doc("userB").collection("notifications").doc("reqNotif1").get()
  );

  // 4) Unauthorized userC CANNOT accept userA -> userB request
  await assertFails(
    userCDb.collection("match_requests").doc("userA_userB").update({ status: "accepted" })
  );

  // 5) Recipient userB (UID > sender UID) creates ONE unique sorted match matches/userA_userB and accepts request
  await assertSucceeds(
    userBDb.collection("matches").doc("userA_userB").set({
      id: "userA_userB",
      user1Id: "userA",
      user2Id: "userB",
      user1Name: "Alice",
      user2Name: "Bob",
      users: ["userA", "userB"],
      lastMessage: "",
      lastMessageSenderId: "",
      unreadCounts: { userA: 0, userB: 0 },
    })
  );
  await assertSucceeds(
    userBDb.collection("match_requests").doc("userA_userB").update({ status: "accepted" })
  );
  await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("reqNotif1").update({
      read: true,
      delivered: true,
      deliveryStatus: "read",
      actionStatus: "accepted",
    })
  );

  // 6) Both users receive match_accepted notification
  await assertSucceeds(
    userBDb.collection("users").doc("userA").collection("notifications").doc("accNotifA").set({
      id: "accNotifA",
      userId: "userA",
      title: "Match Accepted!",
      message: "Bob accepted your match request! Start a conversation now.",
      type: "match_accepted",
      targetId: "userA_userB",
      senderName: "Bob",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    })
  );

  // 7) Both matched users can read match & send/read messages; unmatched userC is strictly DENIED
  await assertSucceeds(userADb.collection("matches").doc("userA_userB").get());
  await assertSucceeds(userBDb.collection("matches").doc("userA_userB").get());
  await assertFails(userCDb.collection("matches").doc("userA_userB").get());

  await assertSucceeds(
    userADb.collection("matches").doc("userA_userB").collection("messages").doc("m1").set({
      id: "m1",
      matchId: "userA_userB",
      senderId: "userA",
      text: "Hi Bob!",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
      localTimestamp: Date.now(),
    })
  );
  await assertSucceeds(
    userBDb.collection("matches").doc("userA_userB").collection("messages").doc("m2").set({
      id: "m2",
      matchId: "userA_userB",
      senderId: "userB",
      text: "Hi Alice!",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
      localTimestamp: Date.now() + 1,
    })
  );
  await assertSucceeds(userADb.collection("matches").doc("userA_userB").collection("messages").doc("m2").get());
  await assertSucceeds(userBDb.collection("matches").doc("userA_userB").collection("messages").doc("m1").get());
  await assertFails(userCDb.collection("matches").doc("userA_userB").collection("messages").doc("m1").get());
  await assertFails(
    userCDb.collection("matches").doc("userA_userB").collection("messages").doc("mIntrude").set({
      id: "mIntrude",
      matchId: "userA_userB",
      senderId: "userC",
      text: "Unmatched intruder",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );
});

test("30. Rejecting a match request updates status to rejected, saves 48h rejection, notifies sender, and never creates a match", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  await assertSucceeds(
    userADb.collection("match_requests").doc("userA_userB").set({
      id: "userA_userB",
      senderId: "userA",
      receiverId: "userB",
      senderName: "Alice",
      status: "pending",
    })
  );

  // userB rejects request + creates 48h rejection + notifies userA
  await assertSucceeds(
    userBDb.collection("match_requests").doc("userA_userB").update({ status: "rejected" })
  );
  await assertSucceeds(
    userBDb.collection("rejections").doc("userB_userA").set({
      id: "userB_userA",
      rejectorUid: "userB",
      rejectedUid: "userA",
    })
  );
  await assertSucceeds(
    userBDb.collection("users").doc("userA").collection("notifications").doc("declined1").set({
      id: "declined1",
      userId: "userA",
      title: "Match Request Declined",
      message: "Your match request was declined by the user.",
      type: "match_rejected",
      targetId: "userA_userB",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    })
  );

  // Neither user can now fabricate a match from a rejected request
  await assertFails(
    userADb.collection("matches").doc("userA_userB").set({
      id: "userA_userB",
      user1Id: "userA",
      user2Id: "userB",
      users: ["userA", "userB"],
    })
  );
});

test("31. Daily message quota rule allows monotonic +1 up to 20 and blocks resets, decrements, deletes, and over-quota writes", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const usageRef = userADb.collection("users").doc("userA").collection("daily_usage").doc("2026-12-07");

  // First message creates quota at 1
  await assertSucceeds(
    usageRef.set({
      dateKey: "2026-12-07",
      messagesSent: 1,
      connectedCallsCount: 0,
      discoverImpressionsCount: 0,
    })
  );

  // Second message increments monotonically to 2
  await assertSucceeds(usageRef.update({ dateKey: "2026-12-07", messagesSent: 2 }));

  // Cannot reset to 0, decrement to 1, skip to 5, tamper with call/discover quota, or delete
  await assertFails(usageRef.update({ messagesSent: 0 }));
  await assertFails(usageRef.update({ messagesSent: 1 }));
  await assertFails(usageRef.update({ messagesSent: 5 }));
  await assertFails(usageRef.update({ messagesSent: 3, connectedCallsCount: 1 }));
  await assertFails(usageRef.update({ messagesSent: 3, discoverImpressionsCount: 5 }));
  await assertFails(usageRef.delete());

  // Seed at limit 20 -> incrementing to 21 MUST fail
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("users").doc("userA").collection("daily_usage").doc("2026-12-08").set({
      dateKey: "2026-12-08",
      messagesSent: 20,
      connectedCallsCount: 0,
      discoverImpressionsCount: 0,
    });
  });
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc("2026-12-08").update({
      dateKey: "2026-12-08",
      messagesSent: 21,
    })
  );
});

test("32. Blocked matched pair is immediately denied from sending new chat messages", async () => {
  const matchId = await seedMatch("userA", "userB");
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  await assertSucceeds(
    userBDb.collection("blocks").doc("userB_userA").set({
      id: "userB_userA",
      blockerUid: "userB",
      blockedUid: "userA",
    })
  );

  await assertFails(
    userADb.collection("matches").doc(matchId).collection("messages").doc("msgBlocked").set({
      id: "msgBlocked",
      matchId,
      senderId: "userA",
      text: "Should be blocked",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );
});

test("33. Atomic batch match acceptance creates canonical match, updates request status, notifies both users, and unlocks chat (while denying non-recipients)", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const userCDb = testEnv.authenticatedContext("userC").firestore();

  // 1) User A sends match request + notification to User B
  await assertSucceeds(
    userADb.collection("match_requests").doc("userA_userB").set({
      id: "userA_userB",
      senderId: "userA",
      receiverId: "userB",
      senderName: "Aarav",
      senderPhotoUrl: "https://i.ibb.co/a.jpg",
      status: "pending",
    })
  );
  await assertSucceeds(
    userADb.collection("users").doc("userB").collection("notifications").doc("reqNotif1").set({
      id: "reqNotif1",
      userId: "userB",
      title: "New Match Request",
      message: "Aarav sent you a match request.",
      type: "match_request",
      targetId: "userA",
      senderName: "Aarav",
      actionStatus: "pending",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    })
  );

  // 2) Unauthorized users (sender userA or bystander userC) CANNOT accept or create match
  const badBatchA = userADb.batch();
  badBatchA.set(userADb.collection("matches").doc("userA_userB"), {
    id: "userA_userB",
    user1Id: "userA",
    user2Id: "userB",
    users: ["userA", "userB"],
  });
  badBatchA.update(userADb.collection("match_requests").doc("userA_userB"), { status: "accepted" });
  await assertFails(badBatchA.commit());

  await assertFails(
    userCDb.collection("match_requests").doc("userA_userB").update({ status: "accepted" })
  );

  // 3) Recipient userB executes exact atomic batch from BondlyRepository.acceptMatchRequest
  const acceptBatch = userBDb.batch();
  acceptBatch.set(userBDb.collection("matches").doc("userA_userB"), {
    id: "userA_userB",
    user1Id: "userA",
    user2Id: "userB",
    user1Name: "Aarav",
    user2Name: "Priya",
    user1Photo: "https://i.ibb.co/a.jpg",
    user2Photo: "https://i.ibb.co/b.jpg",
    users: ["userA", "userB"],
    lastMessage: "",
    lastMessageSenderId: "",
    unreadCounts: { userA: 0, userB: 0 },
  });
  acceptBatch.update(userBDb.collection("match_requests").doc("userA_userB"), {
    status: "accepted",
  });
  await assertSucceeds(acceptBatch.commit());

  // 4) Both users read the canonical match via their Matches list query (non-participant userC gets 0 / denied)
  const matchesForA = await assertSucceeds(
    userADb.collection("matches").where("users", "array-contains", "userA").get()
  );
  const matchesForB = await assertSucceeds(
    userBDb.collection("matches").where("users", "array-contains", "userB").get()
  );
  assert.strictEqual(matchesForA.size, 1);
  assert.strictEqual(matchesForB.size, 1);
  await assertFails(
    userCDb.collection("matches").where("users", "array-contains", "userA").get()
  );
  await assertFails(
    userCDb.collection("matches").get()
  );

  // 5) Recipient reconciles notification & notifies BOTH users
  await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("reqNotif1").update({
      read: true,
      delivered: true,
      deliveryStatus: "read",
      actionStatus: "accepted",
    })
  );
  await assertSucceeds(
    userBDb.collection("users").doc("userA").collection("notifications").doc("accNotifA").set({
      id: "accNotifA",
      userId: "userA",
      title: "Match Accepted!",
      message: "Priya accepted your match request! Start a conversation now.",
      type: "match_accepted",
      targetId: "userA_userB",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    })
  );

  // 6) Messaging is now unlocked for BOTH matched users (and still denied to userC)
  await assertSucceeds(
    userADb.collection("matches").doc("userA_userB").collection("messages").doc("m1").set({
      id: "m1",
      matchId: "userA_userB",
      senderId: "userA",
      text: "Hi Priya!",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );
  await assertFails(
    userCDb.collection("matches").doc("userA_userB").collection("messages").doc("m2").set({
      id: "m2",
      matchId: "userA_userB",
      senderId: "userC",
      text: "Intruder",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );
});

test("34. Admin-sent match request accepted via atomic batch connects Admin and User cleanly", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("admins").doc("adminUid").set({
      active: true,
      role: "super_admin",
    });
  });
  const adminDb = testEnv
    .authenticatedContext("adminUid", {
      email: "admin@bondly.app",
    })
    .firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  await assertSucceeds(
    adminDb.collection("match_requests").doc("adminUid_userB").set({
      id: "adminUid_userB",
      senderId: "adminUid",
      receiverId: "userB",
      senderName: "Bondly Admin",
      senderPhotoUrl: "",
      status: "pending",
    })
  );

  const acceptBatch = userBDb.batch();
  acceptBatch.set(userBDb.collection("matches").doc("adminUid_userB"), {
    id: "adminUid_userB",
    user1Id: "adminUid",
    user2Id: "userB",
    user1Name: "Bondly Admin",
    user2Name: "Priya",
    user1Photo: "",
    user2Photo: "",
    users: ["adminUid", "userB"],
    lastMessage: "",
    lastMessageSenderId: "",
    unreadCounts: { adminUid: 0, userB: 0 },
  });
  acceptBatch.update(userBDb.collection("match_requests").doc("adminUid_userB"), {
    status: "accepted",
  });
  await assertSucceeds(acceptBatch.commit());
});

test("35. Stale notification reconciliation ('resolved') and all core Bondly list queries pass while blocking unauthorized reads", async () => {
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const userCDb = testEnv.authenticatedContext("userC").firestore();

  // Seed a stale pending notification for userB whose request was already removed
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc("userB").collection("notifications").doc("staleNotif1").set({
      id: "staleNotif1",
      userId: "userB",
      title: "New Match Request",
      message: "Someone sent you a match request.",
      type: "match_request",
      targetId: "userA",
      actionStatus: "pending",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    });
  });

  // Owner can reconcile stale notification with actionStatus = 'resolved'
  await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("staleNotif1").update({
      read: true,
      delivered: true,
      deliveryStatus: "read",
      actionStatus: "resolved",
    })
  );

  // Non-owner cannot reconcile or read userB's notifications
  await assertFails(
    userCDb.collection("users").doc("userB").collection("notifications").doc("staleNotif1").update({
      actionStatus: "resolved",
    })
  );

  // Core Bondly scoped list queries all pass static Firestore rules analysis
  await assertSucceeds(
    userBDb.collection("match_requests").where("receiverId", "==", "userB").where("status", "==", "pending").get()
  );
  await assertSucceeds(
    userBDb.collection("match_requests").where("receiverId", "==", "userB").where("senderId", "==", "userA").get()
  );
  await assertSucceeds(
    userBDb.collection("matches").where("users", "array-contains", "userB").get()
  );
  await assertSucceeds(
    userBDb.collection("matches").where("user1Id", "==", "userA").where("user2Id", "==", "userB").get()
  );
  await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications")
      .where("type", "==", "match_request")
      .where("targetId", "==", "userA")
      .get()
  );
  await assertSucceeds(
    userBDb.collection("calls").where("receiverUid", "==", "userB").where("status", "==", "ringing").get()
  );
  await assertSucceeds(
    userBDb.collection("blocks").where("blockerUid", "==", "userB").get()
  );
  await assertSucceeds(
    userBDb.collection("blocks").where("blockedUid", "==", "userB").get()
  );
  await assertSucceeds(
    userBDb.collection("rejections").where("rejectorUid", "==", "userB").get()
  );
});

test("36. Real-time messaging flow: sender writes message + match metadata + chat notification, recipient reads, marks delivered -> seen, resets unread, intruder denied", async () => {
  const matchId = await seedMatch("userA", "userB");
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const userCDb = testEnv.authenticatedContext("userC").firestore();

  const msgId = "client_msg_uuid_1";
  const now = Date.now();
  const preview = "Hello Priya! Testing end-to-end delivery.";

  // 1) Sender (userA) commits atomic write: message + match preview/unread + daily_usage (+1)
  const sendBatch = userADb.batch();
  sendBatch.set(
    userADb.collection("matches").doc(matchId).collection("messages").doc(msgId),
    {
      id: msgId,
      matchId,
      senderId: "userA",
      text: preview,
      imageUrl: "",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
      localTimestamp: now,
    }
  );
  sendBatch.update(userADb.collection("matches").doc(matchId), {
    lastMessage: preview,
    lastMessageSenderId: "userA",
    unreadCounts: { userA: 0, userB: 1 },
  });
  sendBatch.set(
    userADb.collection("users").doc("userA").collection("daily_usage").doc("2026-12-15"),
    {
      dateKey: "2026-12-15",
      messagesSent: 1,
      connectedCallsCount: 0,
      discoverImpressionsCount: 0,
    }
  );
  await assertSucceeds(sendBatch.commit());

  // 2) Sender creates chat notification in recipient's subcollection (Spark fallback)
  await assertSucceeds(
    userADb.collection("users").doc("userB").collection("notifications").doc("chat_notif_1").set({
      id: "chat_notif_1",
      userId: "userB",
      title: "New message from Alice",
      message: preview,
      type: "chat",
      targetId: matchId,
      senderName: "Alice",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
    })
  );

  // 3) Recipient queries their matches list (where users array-contains userB) & sees unread count = 1
  const recipientMatches = await assertSucceeds(
    userBDb.collection("matches").where("users", "array-contains", "userB").get()
  );
  assert.strictEqual(recipientMatches.size, 1);
  assert.strictEqual(recipientMatches.docs[0].data().lastMessage, preview);
  assert.strictEqual(recipientMatches.docs[0].data().unreadCounts.userB, 1);

  // 4) Recipient reads messages subcollection without orderBy('localTimestamp')
  const recipientMsgs = await assertSucceeds(
    userBDb.collection("matches").doc(matchId).collection("messages").get()
  );
  assert.strictEqual(recipientMsgs.size, 1);
  assert.strictEqual(recipientMsgs.docs[0].data().text, preview);
  assert.strictEqual(recipientMsgs.docs[0].data().status, "sent");

  // 5) Recipient updates message status: sent -> delivered -> seen, and resets own unread count
  await assertSucceeds(
    userBDb.collection("matches").doc(matchId).collection("messages").doc(msgId).update({
      status: "delivered",
    })
  );
  await assertSucceeds(
    userBDb.collection("matches").doc(matchId).collection("messages").doc(msgId).update({
      status: "seen",
    })
  );
  await assertSucceeds(
    userBDb.collection("matches").doc(matchId).update({
      "unreadCounts.userB": 0,
    })
  );

  // 6) Sender observes updated "seen" receipt
  const seenSnap = await assertSucceeds(
    userADb.collection("matches").doc(matchId).collection("messages").doc(msgId).get()
  );
  assert.strictEqual(seenSnap.data().status, "seen");

  // 7) Non-participant intruder (userC) is strictly DENIED reading messages, updating status, or writing
  await assertFails(
    userCDb.collection("matches").doc(matchId).collection("messages").get()
  );
  await assertFails(
    userCDb.collection("matches").doc(matchId).collection("messages").doc(msgId).update({
      status: "seen",
    })
  );
  await assertFails(
    userCDb.collection("matches").doc(matchId).collection("messages").doc("intruder_msg").set({
      id: "intruder_msg",
      matchId,
      senderId: "userC",
      text: "Unauthorized",
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
    })
  );
});

// =============================================================================
// 13. Updates 1-4 Regression Tests (Matches Symmetry, Welcome Once, 48h Expiry)
// =============================================================================

async function seedActiveProfile(uid, extra = {}) {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(uid).set({
      userId: uid,
      displayName: uid,
      accountStatus: "active",
      role: "user",
      ...extra,
    });
  });
}

test("37. Mutual matches are immediately queryable by BOTH User A and User B via users/user1Id/user2Id and reject non-participants", async () => {
  await seedActiveProfile("userA");
  await seedActiveProfile("userB");
  await seedActiveProfile("userC");

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const userCDb = testEnv.authenticatedContext("userC").firestore();

  // User A sends match request to User B
  await assertSucceeds(
    userADb.collection("match_requests").doc("userA_userB").set({
      id: "userA_userB",
      senderId: "userA",
      receiverId: "userB",
      senderName: "Alice",
      status: "pending",
    })
  );

  // User B accepts and atomically creates canonical match with partner Member IDs
  const acceptBatch = userBDb.batch();
  acceptBatch.set(userBDb.collection("matches").doc("userA_userB"), {
    id: "userA_userB",
    user1Id: "userA",
    user2Id: "userB",
    user1Name: "Alice",
    user2Name: "Bob",
    user1MemberId: "BD100001",
    user2MemberId: "BD200002",
    users: ["userA", "userB"],
    lastMessage: "",
    lastMessageSenderId: "",
    unreadCounts: { userA: 0, userB: 0 },
  });
  acceptBatch.update(userBDb.collection("match_requests").doc("userA_userB"), {
    status: "accepted",
  });
  await assertSucceeds(acceptBatch.commit());

  // Seed a legacy match document missing `users` array to verify backward-compatible queries
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("matches").doc("legacy_userA_userB_2").set({
      id: "legacy_userA_userB_2",
      user1Id: "userB",
      user2Id: "userA",
      user1Name: "Bob",
      user2Name: "Alice",
    });
  });

  // BOTH User A and User B can query via all 3 live match queries
  const aByUsers = await assertSucceeds(userADb.collection("matches").where("users", "array-contains", "userA").get());
  const aByU1 = await assertSucceeds(userADb.collection("matches").where("user1Id", "==", "userA").get());
  const aByU2 = await assertSucceeds(userADb.collection("matches").where("user2Id", "==", "userA").get());
  assert.strictEqual(aByUsers.size, 1);
  assert.strictEqual(aByU1.size, 1);
  assert.strictEqual(aByU2.size, 1);

  const bByUsers = await assertSucceeds(userBDb.collection("matches").where("users", "array-contains", "userB").get());
  const bByU1 = await assertSucceeds(userBDb.collection("matches").where("user1Id", "==", "userB").get());
  const bByU2 = await assertSucceeds(userBDb.collection("matches").where("user2Id", "==", "userB").get());
  assert.strictEqual(bByUsers.size, 1);
  assert.strictEqual(bByU1.size, 1);
  assert.strictEqual(bByU2.size, 1);

  // Intruder userC cannot read either match
  await assertFails(userCDb.collection("matches").doc("userA_userB").get());
  await assertFails(userCDb.collection("matches").doc("legacy_userA_userB_2").get());
});

test("38. One-time automatic Welcome notification succeeds exactly once per new account and cannot be duplicated or reset", async () => {
  await seedActiveProfile("newUser");
  await seedActiveProfile("otherUser");

  const newUserDb = testEnv.authenticatedContext("newUser").firestore();
  const otherDb = testEnv.authenticatedContext("otherUser").firestore();

  const futureExpiry = new Date(Date.now() + 48 * 60 * 60 * 1000);

  // Other user CANNOT forge a welcome notification for newUser
  await assertFails(
    otherDb.collection("users").doc("newUser").collection("notifications").doc("welcome_newUser").set({
      id: "welcome_newUser",
      userId: "newUser",
      title: "Welcome to Bondly!",
      message: "Welcome to Bondly! Your journey starts here. Complete your profile and discover new connections.",
      type: "welcome",
      targetId: "newUser",
      neverExpires: false,
      expiresAt: futureExpiry,
    })
  );

  // Non-deterministic welcome notification ID is rejected
  await assertFails(
    newUserDb.collection("users").doc("newUser").collection("notifications").doc("random_welcome_id").set({
      id: "random_welcome_id",
      userId: "newUser",
      title: "Welcome to Bondly!",
      message: "Welcome to Bondly! Your journey starts here. Complete your profile and discover new connections.",
      type: "welcome",
      targetId: "newUser",
      neverExpires: false,
      expiresAt: futureExpiry,
    })
  );

  // Atomic batch creating welcome_newUser + setting welcomeNotificationSent = true succeeds ONCE
  const batch = newUserDb.batch();
  batch.set(newUserDb.collection("users").doc("newUser").collection("notifications").doc("welcome_newUser"), {
    id: "welcome_newUser",
    userId: "newUser",
    title: "Welcome to Bondly!",
    message: "Welcome to Bondly! Your journey starts here. Complete your profile and discover new connections.",
    type: "welcome",
    targetId: "newUser",
    read: false,
    delivered: false,
    deliveryStatus: "saved",
    neverExpires: false,
    expiresAt: futureExpiry,
  });
  batch.set(
    newUserDb.collection("users").doc("newUser"),
    { welcomeNotificationSent: true },
    { merge: true }
  );
  await assertSucceeds(batch.commit());

  // Cannot reset welcomeNotificationSent back from true -> false
  await assertFails(
    newUserDb.collection("users").doc("newUser").update({ welcomeNotificationSent: false })
  );

  // Even after welcome notification expires and is deleted by owner, re-creating welcome_newUser is DENIED forever
  await assertSucceeds(
    newUserDb.collection("users").doc("newUser").collection("notifications").doc("welcome_newUser").delete()
  );
  await assertFails(
    newUserDb.collection("users").doc("newUser").collection("notifications").doc("welcome_newUser").set({
      id: "welcome_newUser",
      userId: "newUser",
      title: "Welcome to Bondly!",
      message: "Duplicate attempt",
      type: "welcome",
      targetId: "newUser",
      neverExpires: false,
      expiresAt: futureExpiry,
    })
  );
});

test("39. Successful match notifications forbid expiresAt while ordinary notifications support 48h expiresAt and safe owner cleanup", async () => {
  await seedActiveProfile("userA");
  await seedActiveProfile("userB");

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("matches").doc("userA_userB").set({
      id: "userA_userB",
      user1Id: "userA",
      user2Id: "userB",
      users: ["userA", "userB"],
    });
  });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const expiryTs = new Date(Date.now() + 48 * 60 * 60 * 1000);

  // match_accepted notification with expiresAt is DENIED (must never expire)
  await assertFails(
    userADb.collection("users").doc("userB").collection("notifications").doc("bad_expiring_match").set({
      id: "bad_expiring_match",
      userId: "userB",
      title: "New Match!",
      message: "You matched!",
      type: "match_accepted",
      targetId: "userA_userB",
      neverExpires: false,
      expiresAt: expiryTs,
    })
  );

  // match_accepted notification with neverExpires: true and NO expiresAt SUCCEEDS
  await assertSucceeds(
    userADb.collection("users").doc("userB").collection("notifications").doc("perm_match_notif").set({
      id: "perm_match_notif",
      userId: "userB",
      title: "New Match!",
      message: "You matched!",
      type: "match_accepted",
      targetId: "userA_userB",
      neverExpires: true,
    })
  );

  // Ordinary chat notification with expiresAt SUCCEEDS, and owner can delete it after expiration while match stays intact
  await assertSucceeds(
    userADb.collection("users").doc("userB").collection("notifications").doc("expiring_chat_notif").set({
      id: "expiring_chat_notif",
      userId: "userB",
      title: "New message",
      message: "Hey!",
      type: "chat",
      targetId: "userA_userB",
      neverExpires: false,
      expiresAt: expiryTs,
    })
  );

  await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("expiring_chat_notif").delete()
  );

  // Match document and permanent match notification remain completely untouched
  const matchSnap = await assertSucceeds(userBDb.collection("matches").doc("userA_userB").get());
  assert.strictEqual(matchSnap.exists, true);
  const permNotifSnap = await assertSucceeds(
    userBDb.collection("users").doc("userB").collection("notifications").doc("perm_match_notif").get()
  );
  assert.strictEqual(permNotifSnap.exists, true);
});

test("40. Spark call lifecycle & connected-call daily quota: receiver accepts, caller marks connected once, tamper attempts fail", async () => {
  await seedActiveProfile("userA");
  await seedActiveProfile("userB");
  await seedMatch("userA", "userB");

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const dateKey = "2026-12-18";

  // 1) Caller creates ringing call
  await assertSucceeds(
    userADb.collection("calls").doc("callSpark1").set({
      callId: "callSpark1",
      callerUid: "userA",
      receiverUid: "userB",
      callType: "voice",
      status: "ringing",
      quotaConsumed: false,
      callConnected: false,
    })
  );

  // 2) Caller CANNOT mark call active or accepted, nor mark quotaConsumed while ringing
  await assertFails(
    userADb.collection("calls").doc("callSpark1").update({ status: "active" })
  );
  await assertFails(
    userADb.collection("calls").doc("callSpark1").update({
      callConnected: true,
      quotaConsumed: true,
      quotaConsumedDateKey: dateKey,
    })
  );

  // 3) Receiver transitions ringing -> active, then sets answer + accepted
  await assertSucceeds(
    userBDb.collection("calls").doc("callSpark1").update({ status: "active" })
  );
  await assertSucceeds(
    userBDb.collection("calls").doc("callSpark1").update({
      status: "accepted",
      answer: { type: "answer", sdp: "v=0..." },
    })
  );

  // 4) Caller atomically records connected call quota once in calls + daily_usage
  const quotaBatch = userADb.batch();
  quotaBatch.update(userADb.collection("calls").doc("callSpark1"), {
    callConnected: true,
    quotaConsumed: true,
    quotaConsumedDateKey: dateKey,
  });
  quotaBatch.set(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey),
    {
      dateKey,
      messagesSent: 0,
      connectedCallsCount: 1,
      discoverImpressionsCount: 0,
      countedCallIds: ["callSpark1"],
    }
  );
  await assertSucceeds(quotaBatch.commit());

  // 5) Caller CANNOT exceed 1 connected call/day, reset count to 0, or delete daily_usage
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).update({
      connectedCallsCount: 0,
      countedCallIds: ["callSpark1"],
    })
  );
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).update({
      connectedCallsCount: 2,
      countedCallIds: ["callSpark1", "callSpark2"],
    })
  );
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).delete()
  );

  // 6) Both caller or receiver can end the connected call
  await assertSucceeds(
    userADb.collection("calls").doc("callSpark1").update({ status: "ended", durationSeconds: 42 })
  );
});

test("41. Spark Discover daily quota increments monotonically up to 10/day and verified user public_profile healing succeeds", async () => {
  await seedActiveProfile("userA", { verificationStatus: "verified" });
  await seedActiveProfile("userB", { verificationStatus: "unverified" });

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();
  const dateKey = "2026-12-18";

  // Owner initializes discoverImpressionsCount = 6 -> succeeds
  await assertSucceeds(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).set({
      dateKey,
      messagesSent: 0,
      connectedCallsCount: 0,
      discoverImpressionsCount: 6,
    })
  );

  // Owner monotonically increments 6 -> 10 -> succeeds
  await assertSucceeds(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).update({
      dateKey,
      discoverImpressionsCount: 10,
    })
  );

  // Owner CANNOT decrement 10 -> 4 or exceed 10 -> 11
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).update({
      discoverImpressionsCount: 4,
    })
  );
  await assertFails(
    userADb.collection("users").doc("userA").collection("daily_usage").doc(dateKey).update({
      discoverImpressionsCount: 11,
    })
  );

  // Verified user healing missing public_profiles/{uid} with matching verified status SUCCEEDS
  await assertSucceeds(
    userADb.collection("public_profiles").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      verificationStatus: "verified",
      accountStatus: "active",
      profileCompleted: true,
    })
  );

  // Unverified user CANNOT self-assign verified status on public_profiles/{uid}
  await assertFails(
    userBDb.collection("public_profiles").doc("userB").set({
      userId: "userB",
      displayName: "Bob",
      verificationStatus: "verified",
      accountStatus: "active",
      profileCompleted: true,
    })
  );
});

test("42. Primary photo selection & face verification metadata rules keep biometric fields private and block client self-verification", async () => {
  const userADb = testEnv.authenticatedContext("userA").firestore();
  const adminDb = testEnv.authenticatedContext("adminUser", { role: "admin" }).firestore();

  // Client can record preliminary on-device selfie check and primary photo metadata
  await assertSucceeds(
    userADb.collection("users").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      profilePhotoUrls: ["https://i.ibb.co/p2.jpg", "https://i.ibb.co/p1.jpg"],
      primaryPhotoUrl: "https://i.ibb.co/p2.jpg",
      primaryPhotoIndex: 0,
      totalPhotoCount: 2,
      faceVerificationStatus: "selfie_checked_client",
      faceVerificationMethod: "mlkit_on_device_landmark_liveness",
      faceVerificationReason: "Preliminary on-device check passed",
      faceVerificationAttempts: 1,
      role: "user",
      accountStatus: "active",
    })
  );

  // Client can switch to manual_review_requested
  await assertSucceeds(
    userADb.collection("users").doc("userA").update({
      faceVerificationStatus: "manual_review_requested",
      faceVerificationAttempts: 2,
    })
  );

  // Client CANNOT self-assign faceVerificationStatus == 'verified' on update or create
  await assertFails(
    userADb.collection("users").doc("userA").update({
      faceVerificationStatus: "verified",
    })
  );
  await assertFails(
    testEnv.authenticatedContext("userNew").firestore().collection("users").doc("userNew").set({
      userId: "userNew",
      displayName: "Spoofer",
      faceVerificationStatus: "verified",
    })
  );

  // Admin CAN mark faceVerificationStatus == 'verified'
  await assertSucceeds(
    adminDb.collection("users").doc("userA").update({
      faceVerificationStatus: "verified",
    })
  );

  // Public profile allows primaryPhotoUrl/primaryPhotoIndex but strictly rejects faceVerification* fields
  await assertSucceeds(
    userADb.collection("public_profiles").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      profilePhotoUrls: ["https://i.ibb.co/p2.jpg", "https://i.ibb.co/p1.jpg"],
      primaryPhotoUrl: "https://i.ibb.co/p2.jpg",
      primaryPhotoIndex: 0,
      photoUrl: "https://i.ibb.co/p2.jpg",
      totalPhotoCount: 2,
      profileCompleted: true,
    })
  );
  await assertFails(
    userADb.collection("public_profiles").doc("userA").set({
      userId: "userA",
      displayName: "Alice",
      faceVerificationStatus: "selfie_checked_client",
    })
  );
});

test("43. WebRTC call media-state flags enforce strict caller vs receiver ownership", async () => {
  await seedActiveProfile("userA");
  await seedActiveProfile("userB");
  await seedMatch("userA", "userB");

  const userADb = testEnv.authenticatedContext("userA").firestore();
  const userBDb = testEnv.authenticatedContext("userB").firestore();

  await assertSucceeds(
    userADb.collection("calls").doc("callMedia1").set({
      callId: "callMedia1",
      callerUid: "userA",
      receiverUid: "userB",
      callType: "video",
      status: "ringing",
      callerMicEnabled: true,
      callerCameraEnabled: true,
      receiverMicEnabled: true,
      receiverCameraEnabled: true,
    })
  );

  // Caller can update ONLY callerMicEnabled/callerCameraEnabled
  await assertSucceeds(
    userADb.collection("calls").doc("callMedia1").update({
      callerMicEnabled: false,
      callerCameraEnabled: false,
    })
  );
  await assertFails(
    userADb.collection("calls").doc("callMedia1").update({
      receiverMicEnabled: false,
    })
  );

  // Receiver can update ONLY receiverMicEnabled/receiverCameraEnabled
  await assertSucceeds(
    userBDb.collection("calls").doc("callMedia1").update({
      receiverMicEnabled: false,
      receiverCameraEnabled: true,
    })
  );
  await assertFails(
    userBDb.collection("calls").doc("callMedia1").update({
      callerCameraEnabled: true,
    })
  );
});

// =============================================================================
// 13. Bcoin Wallets & Append-Only Immutable Transaction Ledger
// =============================================================================

test("Bcoin: Completed new user can claim 10 Bcoin welcome bonus exactly once atomically", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc("bcoinNew").set({
      userId: "bcoinNew",
      displayName: "New User",
      profileCompleted: true,
      accountStatus: "active",
    });
  });

  const db = testEnv.authenticatedContext("bcoinNew").firestore();
  const walletRef = db.collection("bcoin_wallets").doc("bcoinNew");
  const txRef = walletRef.collection("transactions").doc("welcome_bcoinNew");

  // Atomic create succeeds
  const batch = db.batch();
  batch.set(walletRef, {
    userId: "bcoinNew",
    balance: 10,
    totalEarned: 10,
    totalSpent: 0,
    welcomeBonusClaimed: true,
    lastTxId: "welcome_bcoinNew",
  });
  batch.set(txRef, {
    id: "welcome_bcoinNew",
    userId: "bcoinNew",
    type: "welcome_bonus",
    amount: 10,
    direction: "credit",
    reason: "Welcome bonus for completing your Bondly profile",
    balanceAfter: 10,
    referenceId: "bcoinNew",
  });
  await assertSucceeds(batch.commit());

  // Other users cannot read the wallet or transactions
  const otherDb = testEnv.authenticatedContext("otherUser").firestore();
  await assertFails(otherDb.collection("bcoin_wallets").doc("bcoinNew").get());
  await assertFails(otherDb.collection("bcoin_wallets").doc("bcoinNew").collection("transactions").doc("welcome_bcoinNew").get());

  // Re-claiming welcome bonus or editing/deleting ledger fails
  await assertFails(
    txRef.update({ amount: 999 })
  );
  await assertFails(
    txRef.delete()
  );
  await assertFails(
    walletRef.delete()
  );
});

test("Bcoin: User cannot self-award extra coins, skip profileCompleted, or break accounting invariants", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc("incompleteUser").set({
      userId: "incompleteUser",
      profileCompleted: false,
      accountStatus: "active",
    });
    await ctx.firestore().collection("users").doc("cheatUser").set({
      userId: "cheatUser",
      profileCompleted: true,
      accountStatus: "active",
    });
  });

  // Incomplete profile cannot claim welcome bonus
  const incDb = testEnv.authenticatedContext("incompleteUser").firestore();
  const incBatch = incDb.batch();
  incBatch.set(incDb.collection("bcoin_wallets").doc("incompleteUser"), {
    userId: "incompleteUser",
    balance: 10,
    totalEarned: 10,
    totalSpent: 0,
    welcomeBonusClaimed: true,
    lastTxId: "welcome_incompleteUser",
  });
  incBatch.set(
    incDb.collection("bcoin_wallets").doc("incompleteUser").collection("transactions").doc("welcome_incompleteUser"),
    {
      id: "welcome_incompleteUser",
      userId: "incompleteUser",
      type: "welcome_bonus",
      amount: 10,
      direction: "credit",
      reason: "Welcome bonus",
      balanceAfter: 10,
    }
  );
  await assertFails(incBatch.commit());

  // Cannot create wallet with > 10 Bcoin
  const cheatDb = testEnv.authenticatedContext("cheatUser").firestore();
  const cheatBatch = cheatDb.batch();
  cheatBatch.set(cheatDb.collection("bcoin_wallets").doc("cheatUser"), {
    userId: "cheatUser",
    balance: 100,
    totalEarned: 100,
    totalSpent: 0,
    welcomeBonusClaimed: true,
    lastTxId: "welcome_cheatUser",
  });
  cheatBatch.set(
    cheatDb.collection("bcoin_wallets").doc("cheatUser").collection("transactions").doc("welcome_cheatUser"),
    {
      id: "welcome_cheatUser",
      userId: "cheatUser",
      type: "welcome_bonus",
      amount: 100,
      direction: "credit",
      reason: "Cheat",
      balanceAfter: 100,
    }
  );
  await assertFails(cheatBatch.commit());
});

test("Bcoin: Valid atomic deductions (1, 3, 5) succeed and invalid/negative/unmatched updates fail", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("bcoin_wallets").doc("spender").set({
      userId: "spender",
      balance: 6,
      totalEarned: 10,
      totalSpent: 4,
      welcomeBonusClaimed: true,
      lastTxId: "welcome_spender",
    });
  });

  const db = testEnv.authenticatedContext("spender").firestore();
  const walletRef = db.collection("bcoin_wallets").doc("spender");

  // Direct balance inflation fails
  await assertFails(walletRef.update({ balance: 100, totalEarned: 104 }));

  // Deduction without matching transaction fails
  await assertFails(walletRef.update({ balance: 5, totalSpent: 5, lastTxId: "missing_tx" }));

  // Valid atomic 5-Bcoin video call deduction succeeds (6 -> 1)
  const b1 = db.batch();
  b1.update(walletRef, { balance: 1, totalSpent: 9, lastTxId: "call_c1_b1" });
  b1.set(walletRef.collection("transactions").doc("call_c1_b1"), {
    id: "call_c1_b1",
    userId: "spender",
    type: "video_call",
    amount: 5,
    direction: "debit",
    reason: "Video call (5-min block #1)",
    balanceAfter: 1,
    referenceId: "c1",
  });
  await assertSucceeds(b1.commit());

  // Attempting 3-Bcoin audio call with only 1 Bcoin left (would go negative) fails
  const b2 = db.batch();
  b2.update(walletRef, { balance: -2, totalSpent: 12, lastTxId: "call_c2_b1" });
  b2.set(walletRef.collection("transactions").doc("call_c2_b1"), {
    id: "call_c2_b1",
    userId: "spender",
    type: "audio_call",
    amount: 3,
    direction: "debit",
    reason: "Audio call (5-min block #1)",
    balanceAfter: -2,
    referenceId: "c2",
  });
  await assertFails(b2.commit());

  // Valid atomic 1-Bcoin message deduction succeeds (1 -> 0)
  const b3 = db.batch();
  b3.update(walletRef, { balance: 0, totalSpent: 10, lastTxId: "msg_m1" });
  b3.set(walletRef.collection("transactions").doc("msg_m1"), {
    id: "msg_m1",
    userId: "spender",
    type: "message_sent",
    amount: 1,
    direction: "debit",
    reason: "Message sent",
    balanceAfter: 0,
    referenceId: "m1",
  });
  await assertSucceeds(b3.commit());

  // Updating ledger entry is denied
  await assertFails(walletRef.collection("transactions").doc("msg_m1").update({ reason: "edited" }));
});

test("Bcoin: Safe 0-balance initialization works once, never resets existing balance, and blocks self-credit/unauth access", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc("legacyNoWallet").set({
      userId: "legacyNoWallet",
      profileCompleted: false,
      accountStatus: "active",
    });
    await db.collection("bcoin_wallets").doc("existingRich").set({
      userId: "existingRich",
      balance: 25,
      totalEarned: 30,
      totalSpent: 5,
      welcomeBonusClaimed: true,
      lastTxId: "call_1",
    });
  });

  // Unauthenticated reads & creates are strictly denied
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("bcoin_wallets").doc("legacyNoWallet").get());
  await assertFails(
    unauthDb.collection("bcoin_wallets").doc("legacyNoWallet").set({
      userId: "legacyNoWallet",
      balance: 0,
      totalEarned: 0,
      totalSpent: 0,
      welcomeBonusClaimed: false,
      lastTxId: "",
    })
  );

  // Authenticated owner CAN initialize a 0-balance wallet safely (even before profileCompleted)
  const ownerDb = testEnv.authenticatedContext("legacyNoWallet").firestore();
  const ownerRef = ownerDb.collection("bcoin_wallets").doc("legacyNoWallet");
  await assertSucceeds(
    ownerRef.set({
      userId: "legacyNoWallet",
      balance: 0,
      totalEarned: 0,
      totalSpent: 0,
      welcomeBonusClaimed: false,
      lastTxId: "",
    })
  );
  const createdSnap = await assertSucceeds(ownerRef.get());
  assert.strictEqual(createdSnap.data().balance, 0);
  assert.strictEqual(createdSnap.data().welcomeBonusClaimed, false);

  // Owner CANNOT later inflate balance or flip welcomeBonusClaimed on their 0-balance wallet
  await assertFails(ownerRef.update({ balance: 10, totalEarned: 10, welcomeBonusClaimed: true, lastTxId: "welcome_legacyNoWallet" }));
  // Owner CANNOT debit a 0-balance wallet below zero
  const negBatch = ownerDb.batch();
  negBatch.update(ownerRef, { balance: -1, totalSpent: 1, lastTxId: "msg_neg" });
  negBatch.set(ownerRef.collection("transactions").doc("msg_neg"), {
    id: "msg_neg",
    userId: "legacyNoWallet",
    type: "message_sent",
    amount: 1,
    direction: "debit",
    reason: "Attempt negative",
    balanceAfter: -1,
  });
  await assertFails(negBatch.commit());

  // Existing user with 25 Bcoin can read their wallet and CANNOT overwrite/reset it to 0 or 10
  const existingDb = testEnv.authenticatedContext("existingRich").firestore();
  const existingRef = existingDb.collection("bcoin_wallets").doc("existingRich");
  const existingSnap = await assertSucceeds(existingRef.get());
  assert.strictEqual(existingSnap.data().balance, 25);
  await assertFails(
    existingRef.set({
      userId: "existingRich",
      balance: 0,
      totalEarned: 0,
      totalSpent: 0,
      welcomeBonusClaimed: false,
      lastTxId: "",
    })
  );
  const afterAttempt = await assertSucceeds(existingRef.get());
  assert.strictEqual(afterAttempt.data().balance, 25);

  // Another authenticated user CANNOT read or initialize legacyNoWallet / existingRich
  const otherDb = testEnv.authenticatedContext("strangerUid").firestore();
  await assertFails(otherDb.collection("bcoin_wallets").doc("legacyNoWallet").get());
  await assertFails(otherDb.collection("bcoin_wallets").doc("existingRich").get());
  await assertFails(
    otherDb.collection("bcoin_wallets").doc("newTargetUid").set({
      userId: "newTargetUid",
      balance: 0,
      totalEarned: 0,
      totalSpent: 0,
      welcomeBonusClaimed: false,
      lastTxId: "",
    })
  );

  // Fake 0-balance wallet with pre-set welcomeBonusClaimed=true is rejected
  const liarDb = testEnv.authenticatedContext("liarUid").firestore();
  await assertFails(
    liarDb.collection("bcoin_wallets").doc("liarUid").set({
      userId: "liarUid",
      balance: 0,
      totalEarned: 0,
      totalSpent: 0,
      welcomeBonusClaimed: true,
      lastTxId: "",
    })
  );
});

test("Bcoin: Legacy null/missing accountStatus users can initialize a 0-balance wallet while suspended/banned remain denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc("legacyNullStatus").set({
      userId: "legacyNullStatus",
      profileCompleted: true,
      accountStatus: null,
    });
    await db.collection("users").doc("legacyMissingStatus").set({
      userId: "legacyMissingStatus",
      profileCompleted: true,
    });
    await db.collection("users").doc("suspendedUser").set({
      userId: "suspendedUser",
      profileCompleted: true,
      accountStatus: "suspended",
    });
    await db.collection("users").doc("bannedUser").set({
      userId: "bannedUser",
      profileCompleted: true,
      accountStatus: "banned",
    });
  });

  const makeZeroWallet = (uid) => ({
    userId: uid,
    balance: 0,
    totalEarned: 0,
    totalSpent: 0,
    welcomeBonusClaimed: false,
    lastTxId: "",
  });

  await assertSucceeds(
    testEnv.authenticatedContext("legacyNullStatus").firestore()
      .collection("bcoin_wallets").doc("legacyNullStatus").set(makeZeroWallet("legacyNullStatus"))
  );
  await assertSucceeds(
    testEnv.authenticatedContext("legacyMissingStatus").firestore()
      .collection("bcoin_wallets").doc("legacyMissingStatus").set(makeZeroWallet("legacyMissingStatus"))
  );
  await assertFails(
    testEnv.authenticatedContext("suspendedUser").firestore()
      .collection("bcoin_wallets").doc("suspendedUser").set(makeZeroWallet("suspendedUser"))
  );
  await assertFails(
    testEnv.authenticatedContext("bannedUser").firestore()
      .collection("bcoin_wallets").doc("bannedUser").set(makeZeroWallet("bannedUser"))
  );
});

// =============================================================================
// Admin Panel RBAC, Global Config, Ad Config & Bcoin Finance Tests
// =============================================================================

async function seedRbacAdmins() {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("admins").doc("superAdminUid").set({ active: true, role: "super_admin" });
    await db.collection("admins").doc("modUid").set({ active: true, role: "moderator" });
    await db.collection("admins").doc("financeUid").set({ active: true, role: "finance_admin" });
    await db.collection("admins").doc("analystUid").set({ active: true, role: "analyst" });
    await db.collection("admins").doc("inactiveAdminUid").set({ active: false, role: "super_admin" });
  });
}

test("RBAC: app_config/global and ad_config/global enforce super_admin writes and safe authenticated reads", async () => {
  await seedRbacAdmins();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("app_config").doc("global").set({
      maintenanceMode: false,
      minVersionCode: 2,
      latestVersionCode: 3,
      welcomeBonusEnabled: true,
    });
    await ctx.firestore().collection("app_config").doc("internal_draft").set({
      maintenanceMode: true,
    });
    await ctx.firestore().collection("ad_config").doc("global").set({
      adsEnabled: true,
      testMode: false,
      appOpenEnabled: true,
    });
  });

  const unauthedDb = testEnv.unauthenticatedContext().firestore();
  const userDb = testEnv.authenticatedContext("normalUser").firestore();
  const superDb = testEnv.authenticatedContext("superAdminUid").firestore();
  const modDb = testEnv.authenticatedContext("modUid").firestore();
  const financeDb = testEnv.authenticatedContext("financeUid").firestore();
  const analystDb = testEnv.authenticatedContext("analystUid").firestore();
  const inactiveDb = testEnv.authenticatedContext("inactiveAdminUid").firestore();

  // Unauthenticated denied
  await assertFails(unauthedDb.collection("app_config").doc("global").get());
  await assertFails(unauthedDb.collection("ad_config").doc("global").get());

  // Normal authenticated users can read 'global' only, cannot read other config docs, cannot list or write
  await assertSucceeds(userDb.collection("app_config").doc("global").get());
  await assertSucceeds(userDb.collection("ad_config").doc("global").get());
  await assertFails(userDb.collection("app_config").doc("internal_draft").get());
  await assertFails(userDb.collection("app_config").get());
  await assertFails(userDb.collection("app_config").doc("global").update({ maintenanceMode: true }));
  await assertFails(userDb.collection("ad_config").doc("global").update({ adsEnabled: false }));

  // Inactive admin denied non-global reads and writes
  await assertFails(inactiveDb.collection("app_config").doc("internal_draft").get());
  await assertFails(inactiveDb.collection("app_config").doc("global").update({ maintenanceMode: true }));

  // Moderator, finance_admin, analyst can read all config docs but CANNOT write
  for (const db of [modDb, financeDb, analystDb]) {
    await assertSucceeds(db.collection("app_config").doc("global").get());
    await assertSucceeds(db.collection("app_config").doc("internal_draft").get());
    await assertSucceeds(db.collection("ad_config").doc("global").get());
    await assertFails(db.collection("app_config").doc("global").update({ forceUpdate: true }));
    await assertFails(db.collection("ad_config").doc("global").update({ adsEnabled: false }));
  }

  // Super admin can create/update with valid fields, cannot set wrong types, cannot delete
  await assertSucceeds(
    superDb.collection("app_config").doc("global").set({
      maintenanceMode: true,
      maintenanceMessage: "Scheduled upgrade",
      forceUpdate: false,
      minVersionCode: 3,
      welcomeBonusAmount: 10,
      customNonSecretFlag: "ok",
    }, { merge: true })
  );
  await assertSucceeds(
    superDb.collection("ad_config").doc("global").set({
      adsEnabled: true,
      appOpenEnabled: true,
      interstitialEnabled: false,
      appOpenAdUnitId: "ca-app-pub-123/456",
    }, { merge: true })
  );
  await assertFails(superDb.collection("app_config").doc("global").update({ maintenanceMode: "yes" }));
  await assertFails(superDb.collection("app_config").doc("global").update({ minVersionCode: 0 }));
  await assertFails(superDb.collection("ad_config").doc("global").update({ adsEnabled: 1 }));
  await assertFails(superDb.collection("app_config").doc("global").delete());
  await assertFails(superDb.collection("ad_config").doc("global").delete());
});

test("RBAC: Bcoin wallets, collectionGroup('transactions'), and admin adjustments enforce finance permissions", async () => {
  await seedRbacAdmins();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("bcoin_wallets").doc("alice").set({
      userId: "alice",
      balance: 10,
      totalEarned: 10,
      totalSpent: 0,
      welcomeBonusClaimed: true,
      lastTxId: "welcome_alice",
    });
    await db.collection("bcoin_wallets").doc("alice").collection("transactions").doc("welcome_alice").set({
      id: "welcome_alice",
      userId: "alice",
      type: "welcome_bonus",
      amount: 10,
      direction: "credit",
      reason: "Welcome bonus",
      balanceAfter: 10,
    });
    await db.collection("bcoin_wallets").doc("bob").set({
      userId: "bob",
      balance: 5,
      totalEarned: 10,
      totalSpent: 5,
      welcomeBonusClaimed: true,
      lastTxId: "call_1",
    });
    await db.collection("bcoin_wallets").doc("bob").collection("transactions").doc("call_1").set({
      id: "call_1",
      userId: "bob",
      type: "video_call",
      amount: 5,
      direction: "debit",
      reason: "Video call",
      balanceAfter: 5,
    });
  });

  const aliceDb = testEnv.authenticatedContext("alice").firestore();
  const modDb = testEnv.authenticatedContext("modUid").firestore();
  const financeDb = testEnv.authenticatedContext("financeUid").firestore();
  const analystDb = testEnv.authenticatedContext("analystUid").firestore();
  const superDb = testEnv.authenticatedContext("superAdminUid").firestore();

  // Normal user denied other wallet, wallet list, and collectionGroup('transactions')
  await assertFails(aliceDb.collection("bcoin_wallets").doc("bob").get());
  await assertFails(aliceDb.collection("bcoin_wallets").get());
  await assertFails(aliceDb.collectionGroup("transactions").get());

  // Moderator CANNOT read or modify Bcoin wallets or transaction ledger
  await assertFails(modDb.collection("bcoin_wallets").doc("alice").get());
  await assertFails(modDb.collection("bcoin_wallets").get());
  await assertFails(modDb.collectionGroup("transactions").get());
  await assertFails(modDb.collection("bcoin_wallets").doc("alice").update({ balance: 20, totalEarned: 20 }));

  // Analyst can read wallets & collectionGroup('transactions') but CANNOT mutate
  const analystWallets = await assertSucceeds(analystDb.collection("bcoin_wallets").get());
  assert.strictEqual(analystWallets.size, 2);
  const analystTxs = await assertSucceeds(analystDb.collectionGroup("transactions").get());
  assert.strictEqual(analystTxs.size, 2);
  await assertFails(analystDb.collection("bcoin_wallets").doc("alice").update({ balance: 20, totalEarned: 20 }));

  // Finance admin can read all wallets & collectionGroup('transactions') and apply atomic admin_credit
  const finTxs = await assertSucceeds(financeDb.collectionGroup("transactions").get());
  assert.strictEqual(finTxs.size, 2);

  const creditBatch = financeDb.batch();
  creditBatch.update(financeDb.collection("bcoin_wallets").doc("alice"), {
    balance: 1010,
    totalEarned: 1010,
    lastTxId: "adj_credit_1",
  });
  creditBatch.set(
    financeDb.collection("bcoin_wallets").doc("alice").collection("transactions").doc("adj_credit_1"),
    {
      id: "adj_credit_1",
      userId: "alice",
      type: "admin_credit",
      amount: 1000,
      direction: "credit",
      reason: "Customer support compensation",
      balanceAfter: 1010,
      adminUid: "financeUid",
      note: "Ticket #101",
    }
  );
  await assertSucceeds(creditBatch.commit());

  // Finance admin CANNOT violate accounting invariant (balance != totalEarned - totalSpent)
  await assertFails(
    financeDb.collection("bcoin_wallets").doc("alice").update({
      balance: 9999,
      totalEarned: 1010,
    })
  );

  // Finance admin CANNOT spoof another admin's adminUid in ledger
  await assertFails(
    financeDb.collection("bcoin_wallets").doc("alice").collection("transactions").doc("spoof_tx").set({
      id: "spoof_tx",
      userId: "alice",
      type: "admin_credit",
      amount: 50,
      direction: "credit",
      reason: "Spoof",
      balanceAfter: 1060,
      adminUid: "superAdminUid",
    })
  );

  // Wallet delete and ledger update/delete are strictly DENIED even for super_admin
  await assertFails(superDb.collection("bcoin_wallets").doc("alice").delete());
  await assertFails(
    superDb.collection("bcoin_wallets").doc("alice").collection("transactions").doc("adj_credit_1").update({ reason: "tampered" })
  );
  await assertFails(
    superDb.collection("bcoin_wallets").doc("alice").collection("transactions").doc("adj_credit_1").delete()
  );
});

test("RBAC: Role isolation across moderator, finance_admin, analyst, and super_admin", async () => {
  await seedRbacAdmins();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc("target").set({
      userId: "target",
      displayName: "Target User",
      role: "user",
      accountStatus: "active",
      verificationStatus: "pending",
      profilePhotoUrls: ["https://i.ibb.co/a.jpg"],
      totalPhotoCount: 1,
    });
    await db.collection("users").doc("target").collection("private").doc("contact").set({
      userId: "target",
      maskedMobileNumber: "9876543210",
    });
    await db.collection("public_profiles").doc("target").set({
      userId: "target",
      displayName: "Target User",
      accountStatus: "active",
      verificationStatus: "pending",
      profilePhotoUrls: ["https://i.ibb.co/a.jpg"],
      totalPhotoCount: 1,
    });
    await db.collection("public_user_index").doc("BD123456").set({
      memberId: "BD123456",
      publicUserId: "BD123456",
      userId: "target",
      displayName: "Target User",
      photoUrl: "https://i.ibb.co/a.jpg",
    });
    await db.collection("matches").doc("target_other").set({
      id: "target_other",
      user1Id: "target",
      user2Id: "other",
      users: ["target", "other"],
      lastMessage: "Hi",
    });
    await db.collection("matches").doc("target_other").collection("messages").doc("m1").set({
      id: "m1",
      matchId: "target_other",
      senderId: "target",
      text: "Hello there",
      status: "sent",
    });
    await db.collection("reports").doc("rep1").set({
      id: "rep1",
      reporterUid: "other",
      reportedUid: "target",
      reason: "Spam",
      status: "pending",
    });
  });

  const modDb = testEnv.authenticatedContext("modUid").firestore();
  const financeDb = testEnv.authenticatedContext("financeUid").firestore();
  const analystDb = testEnv.authenticatedContext("analystUid").firestore();
  const superDb = testEnv.authenticatedContext("superAdminUid").firestore();

  // Moderator can moderate status, verification, photos, reports, and read/delete matches/messages
  await assertSucceeds(modDb.collection("users").doc("target").update({
    accountStatus: "suspended",
    verificationStatus: "rejected",
    profilePhotoUrls: [],
    totalPhotoCount: 0,
  }));
  await assertSucceeds(modDb.collection("public_profiles").doc("target").update({
    accountStatus: "suspended",
    verificationStatus: "rejected",
    profilePhotoUrls: [],
    totalPhotoCount: 0,
  }));
  await assertSucceeds(modDb.collection("public_user_index").doc("BD123456").update({ photoUrl: "" }));
  await assertSucceeds(modDb.collection("reports").doc("rep1").update({ status: "resolved", adminNotes: "Actioned" }));
  await assertSucceeds(modDb.collection("matches").doc("target_other").collection("messages").doc("m1").get());

  // Moderator CANNOT change user role, read private contact data, delete users, or send broadcasts
  await assertFails(modDb.collection("users").doc("target").update({ role: "admin" }));
  await assertFails(modDb.collection("users").doc("target").collection("private").doc("contact").get());
  await assertFails(modDb.collection("users").doc("target").delete());
  await assertFails(modDb.collection("broadcasts").doc("b_mod").set({
    broadcastId: "b_mod",
    adminUid: "modUid",
    title: "Nope",
    message: "Blocked",
    targetAudience: "all",
  }));

  // Finance admin CANNOT read private chats, reports, or users/private
  await assertFails(financeDb.collection("matches").doc("target_other").collection("messages").doc("m1").get());
  await assertFails(financeDb.collection("reports").doc("rep1").get());
  await assertFails(financeDb.collection("users").doc("target").collection("private").doc("contact").get());

  // Analyst is read-only for reports & matches, denied private chats & mutations, allowed own audit log append
  await assertSucceeds(analystDb.collection("reports").doc("rep1").get());
  await assertSucceeds(analystDb.collection("matches").doc("target_other").get());
  await assertFails(analystDb.collection("matches").doc("target_other").collection("messages").doc("m1").get());
  await assertFails(analystDb.collection("reports").doc("rep1").update({ status: "dismissed" }));
  await assertSucceeds(analystDb.collection("admin_audit_logs").doc("log_analyst").set({
    logId: "log_analyst",
    adminUid: "analystUid",
    action: "viewed_analytics",
  }));

  // Non-super_admin cannot list /admins; super_admin can read private contact and list /admins
  await assertFails(modDb.collection("admins").get());
  await assertFails(financeDb.collection("admins").get());
  await assertSucceeds(superDb.collection("admins").get());
  await assertSucceeds(superDb.collection("users").doc("target").collection("private").doc("contact").get());

  // Each active admin can read ONLY their own /admins/{uid} doc
  const modOwnDoc = await assertSucceeds(modDb.collection("admins").doc("modUid").get());
  assert.strictEqual(modOwnDoc.data().role, "moderator");
  await assertFails(modDb.collection("admins").doc("superAdminUid").get());
});

test("Contact Protection: reports enforce redacted match-verified creation, moderator-only review, and temp restrictions", async () => {
  await seedRbacAdmins();
  await seedMatch("senderUid", "recipientUid");
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc("senderUid").set({
      userId: "senderUid",
      displayName: "Sender",
      role: "user",
      accountStatus: "active",
    });
    await db.collection("users").doc("recipientUid").set({
      userId: "recipientUid",
      displayName: "Recipient",
      role: "user",
      accountStatus: "active",
    });
  });

  const senderDb = testEnv.authenticatedContext("senderUid").firestore();
  const recipientDb = testEnv.authenticatedContext("recipientUid").firestore();
  const outsiderDb = testEnv.authenticatedContext("outsiderUid").firestore();
  const modDb = testEnv.authenticatedContext("modUid").firestore();
  const financeDb = testEnv.authenticatedContext("financeUid").firestore();
  const analystDb = testEnv.authenticatedContext("analystUid").firestore();
  const superDb = testEnv.authenticatedContext("superAdminUid").firestore();

  const matchId = "recipientUid_senderUid"; // sorted canonical ID
  const validReport = {
    id: "cpr_1",
    senderUid: "senderUid",
    recipientUid: "recipientUid",
    matchId,
    category: "phone_number",
    severity: "MEDIUM",
    detectionReason: "10-digit Indian mobile number detected.",
    matchedPatternType: "indian_mobile_10digit",
    confidence: "HIGH",
    confidenceScore: 95,
    redactedPreview: "Call me at [REDACTED PHONE]",
    violationCount: 1,
    priority: "normal",
    status: "pending",
    actionTaken: "none",
  };

  // Sender can submit valid redacted pending report for their own confirmed match
  await assertSucceeds(senderDb.collection("contact_protection_reports").doc("cpr_1").set(validReport));

  // Sender can also submit a HIGH-severity escalated threat_or_coercion report
  await assertSucceeds(
    senderDb.collection("contact_protection_reports").doc("cpr_high_1").set({
      ...validReport,
      id: "cpr_high_1",
      category: "threat_or_coercion",
      severity: "HIGH",
      priority: "escalated",
      detectionReason: "Threat, intimidation, blackmail, or coercive language detected.",
      matchedPatternType: "threat_or_coercion",
      redactedPreview: "Escalated safety violation [REDACTED PHONE]",
    })
  );

  // Reject invalid category or severity enum values
  await assertFails(
    senderDb.collection("contact_protection_reports").doc("cpr_bad_cat").set({
      ...validReport,
      id: "cpr_bad_cat",
      category: "arbitrary_invalid_category",
    })
  );
  await assertFails(
    senderDb.collection("contact_protection_reports").doc("cpr_bad_sev").set({
      ...validReport,
      id: "cpr_bad_sev",
      severity: "CRITICAL_INVALID",
    })
  );

  // Sender CANNOT spoof another sender, fake match, or pre-approve report
  await assertFails(
    senderDb.collection("contact_protection_reports").doc("cpr_spoof").set({
      ...validReport,
      id: "cpr_spoof",
      senderUid: "recipientUid",
      recipientUid: "senderUid",
    })
  );
  await assertFails(
    senderDb.collection("contact_protection_reports").doc("cpr_fake_match").set({
      ...validReport,
      id: "cpr_fake_match",
      matchId: "nonexistent_match",
    })
  );
  await assertFails(
    senderDb.collection("contact_protection_reports").doc("cpr_preapproved").set({
      ...validReport,
      id: "cpr_preapproved",
      status: "approved",
      moderatorNotes: "Self-approved",
    })
  );

  // Ordinary users (including sender & recipient), finance_admin, and analyst CANNOT read/list/update/delete
  for (const db of [senderDb, recipientDb, outsiderDb, financeDb, analystDb]) {
    await assertFails(db.collection("contact_protection_reports").doc("cpr_1").get());
    await assertFails(db.collection("contact_protection_reports").doc("cpr_high_1").get());
    await assertFails(db.collection("contact_protection_reports").get());
    await assertFails(db.collection("contact_protection_reports").doc("cpr_1").update({ status: "rejected" }));
    await assertFails(db.collection("contact_protection_reports").doc("cpr_1").delete());
  }

  // Moderator can read, list, filter by category & severity, review (Approve / Reject / Warning / Temp Restriction / Suspend),
  // apply temporary chat restriction on sender, send 'safety' warning notification, and log audit entry.
  const modList = await assertSucceeds(modDb.collection("contact_protection_reports").get());
  assert.strictEqual(modList.size, 2);

  const highThreats = await assertSucceeds(
    modDb.collection("contact_protection_reports")
      .where("category", "==", "threat_or_coercion")
      .where("severity", "==", "HIGH")
      .get()
  );
  assert.strictEqual(highThreats.size, 1);
  assert.strictEqual(highThreats.docs[0].data().priority, "escalated");

  // Moderator cannot update report to an invalid severity enum
  await assertFails(
    modDb.collection("contact_protection_reports").doc("cpr_1").update({
      severity: "INVALID",
    })
  );

  await assertSucceeds(
    modDb.collection("contact_protection_reports").doc("cpr_1").update({
      status: "temp_restricted",
      actionTaken: "temporary_restriction",
      moderatorUid: "modUid",
      moderatorNotes: "Repeat phone-number attempt; 24h chat restriction applied.",
      reviewedAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  const restrictUntil = new Date(Date.now() + 24 * 60 * 60 * 1000);
  await assertSucceeds(
    modDb.collection("users").doc("senderUid").update({
      chatRestrictedUntil: restrictUntil,
      chatRestrictionReason: "Repeated contact-sharing violation",
    })
  );

  // Moderator can send 'safety' notification (but NOT arbitrary 'admin_announcement')
  await assertSucceeds(
    modDb.collection("users").doc("senderUid").collection("notifications").doc("mod_warn_1").set({
      id: "mod_warn_1",
      userId: "senderUid",
      title: "Moderator Warning",
      message: "Please do not share phone numbers on Mini Match.",
      type: "safety",
      read: false,
    })
  );
  await assertFails(
    modDb.collection("users").doc("senderUid").collection("notifications").doc("mod_ann_1").set({
      id: "mod_ann_1",
      userId: "senderUid",
      title: "Fake Broadcast",
      message: "Not allowed for moderator role",
      type: "admin_announcement",
      read: false,
    })
  );

  // Sender CANNOT remove or modify their own temporary chat restriction
  await assertFails(
    senderDb.collection("users").doc("senderUid").update({
      chatRestrictedUntil: new Date(Date.now() - 60000),
    })
  );
  await assertFails(
    senderDb.collection("users").doc("senderUid").update({
      chatRestrictionReason: "Cleared myself",
    })
  );

  // Moderator can append audit log for their decision; moderator CANNOT delete report (super_admin only)
  await assertSucceeds(
    modDb.collection("admin_audit_logs").doc("audit_cpr_1").set({
      logId: "audit_cpr_1",
      adminUid: "modUid",
      action: "CONTACT_PROTECTION_TEMP_RESTRICTED",
      targetUserId: "senderUid",
      details: "Applied 24h chat restriction on report cpr_1",
    })
  );
  await assertFails(modDb.collection("contact_protection_reports").doc("cpr_1").delete());
  await assertSucceeds(superDb.collection("contact_protection_reports").doc("cpr_1").delete());
  await assertSucceeds(superDb.collection("contact_protection_reports").doc("cpr_high_1").delete());
});

test("52. Full new-user Google registration lifecycle succeeds (FCM stub -> Member ID -> full 44-field profile -> public projection -> welcome notification -> 10 Bcoin bonus -> reopen)", async () => {
  const uid = "newGoogleRegUser";
  const memberId = "BD482910";
  const db = testEnv.authenticatedContext(uid, { email: "newuser@gmail.com" }).firestore();
  const now = new Date();
  const urls5 = Array.from({ length: 5 }, (_, k) => `https://res.cloudinary.com/demo/image/upload/p${k}.jpg`);

  // 1) Onboarding FCM token & presence sync creates partial /users/{uid} stub (reproducing live gC0vQ2)
  await assertSucceeds(
    db.collection("users").doc(uid).set({
      userId: uid,
      fcmTokens: ["fcm_tok_1"],
      fcmTokenUpdatedAt: now,
      lastActiveAt: now,
    }, { merge: true })
  );
  await assertSucceeds(
    db.collection("users").doc(uid).collection("private").doc("account").set({
      userId: uid,
      fcmTokens: ["fcm_tok_1"],
      updatedAt: now,
    }, { merge: true })
  );
  await assertSucceeds(
    db.collection("users").doc(uid).set({
      userId: uid,
      isOnline: true,
      appState: "foreground",
      activeChatMatchId: "",
      lastActiveAt: now,
    }, { merge: true })
  );

  // 2) Atomic allocateUniqueMemberId transaction over stub doc fills missing defaults safely
  await assertSucceeds(
    db.runTransaction(async (tx) => {
      const userRef = db.collection("users").doc(uid);
      await tx.get(userRef);
      const memberRef = db.collection("member_ids").doc(memberId);
      const indexRef = db.collection("public_user_index").doc(memberId);
      await tx.get(memberRef);
      await tx.get(indexRef);
      tx.set(memberRef, { memberId, userId: uid, createdAt: now });
      tx.set(indexRef, { memberId, publicUserId: memberId, userId: uid }, { merge: true });
      tx.set(userRef, {
        userId: uid,
        memberId,
        publicUserId: memberId,
        role: "user",
        accountStatus: "active",
        profileCompleted: false,
        createdAt: now,
        updatedAt: now,
      }, { merge: true });
    })
  );

  // 3) completeOnboardingProfile writes ALL 44 UserProfile fields including chatRestrictedUntil: null & chatRestrictionReason: ""
  const fullProfile = {
    userId: uid,
    memberId,
    publicUserId: memberId,
    displayName: "Aarav Sharma",
    dob: "15/06/1998",
    age: 28,
    bio: "Coffee lover and weekend traveler.",
    gender: "Man",
    interests: ["Travel", "Music", "Coffee"],
    city: "Mumbai",
    state: "Maharashtra",
    maskedMobileNumber: "9876543210",
    isMobileVerified: false,
    mobileConfirmationStatus: "in_app_confirmed",
    profilePhotoUrls: urls5,
    primaryPhotoUrl: urls5[0],
    primaryPhotoIndex: 0,
    totalPhotoCount: 5,
    datingPreference: "Women",
    rulesAccepted: true,
    profileCompleted: true,
    verificationStatus: "unverified",
    faceVerificationStatus: "selfie_checked_client",
    faceVerificationMethod: "mlkit_selfie",
    faceVerificationReason: "",
    faceVerificationAttempts: 1,
    faceVerificationConsentAt: now,
    faceVerificationUpdatedAt: now,
    accountStatus: "active",
    chatRestrictedUntil: null,
    chatRestrictionReason: "",
    allowCallsFrom: "matches",
    showOnlineStatus: true,
    isOnline: false,
    isPremium: false,
    userLevel: 2,
    activeDaysCount: 1,
    lastActiveDate: "",
    role: "user",
    welcomeNotificationSent: false,
    fcmTokens: ["fcm_tok_1"],
    createdAt: now,
    updatedAt: now,
    lastActiveAt: now,
  };
  await assertSucceeds(db.collection("users").doc(uid).set(fullProfile, { merge: true }));

  // 4) Direct brand-new create with ALL 44 fields (no prior stub) ALSO succeeds
  const freshUid = "freshDirectCreateUid";
  const freshDb = testEnv.authenticatedContext(freshUid, { email: "fresh@gmail.com" }).firestore();
  await assertSucceeds(
    freshDb.collection("users").doc(freshUid).set({
      ...fullProfile,
      userId: freshUid,
      memberId: "",
      publicUserId: "",
    })
  );

  // 5) Private account subcollection, public_profiles, and public_user_index sync succeed
  await assertSucceeds(
    db.collection("users").doc(uid).collection("private").doc("account").set({
      userId: uid,
      maskedMobileNumber: "9876543210",
      isMobileVerified: false,
      mobileConfirmationStatus: "in_app_confirmed",
      dob: "15/06/1998",
      fcmTokens: ["fcm_tok_1"],
      updatedAt: now,
    }, { merge: true })
  );
  await assertSucceeds(
    db.collection("public_profiles").doc(uid).set({
      userId: uid,
      memberId,
      publicUserId: memberId,
      displayName: fullProfile.displayName,
      age: fullProfile.age,
      bio: fullProfile.bio,
      gender: fullProfile.gender,
      interests: fullProfile.interests,
      city: fullProfile.city,
      state: fullProfile.state,
      profilePhotoUrls: urls5,
      primaryPhotoUrl: urls5[0],
      primaryPhotoIndex: 0,
      photoUrl: urls5[0],
      totalPhotoCount: 5,
      datingPreference: "Women",
      profileCompleted: true,
      verificationStatus: "unverified",
      accountStatus: "active",
      allowCallsFrom: "matches",
      showOnlineStatus: true,
      isOnline: false,
      userLevel: 2,
      createdAt: now,
      updatedAt: now,
      lastActiveAt: now,
    }, { merge: true })
  );
  await assertSucceeds(
    db.collection("public_user_index").doc(memberId).set({
      memberId,
      publicUserId: memberId,
      userId: uid,
      displayName: fullProfile.displayName,
      city: fullProfile.city,
      state: fullProfile.state,
      bio: fullProfile.bio,
      interests: fullProfile.interests,
      gender: fullProfile.gender,
      age: fullProfile.age,
      photoUrl: urls5[0],
      isOnline: false,
      lastActiveAt: now,
    }, { merge: true })
  );

  // 6) One-time welcome notification & 10-Bcoin welcome bonus succeed
  await assertSucceeds(
    db.runTransaction(async (tx) => {
      const userRef = db.collection("users").doc(uid);
      const welcomeRef = userRef.collection("notifications").doc(`welcome_${uid}`);
      await tx.get(userRef);
      await tx.get(welcomeRef);
      tx.set(welcomeRef, {
        id: `welcome_${uid}`,
        userId: uid,
        type: "welcome",
        title: "Welcome to Mini Match",
        message: "Welcome! Your profile is ready.",
        senderName: "Mini Match Team",
        read: false,
        delivered: true,
        deliveryStatus: "delivered",
        neverExpires: true,
        createdAt: now,
      });
      tx.set(userRef, { welcomeNotificationSent: true, updatedAt: now }, { merge: true });
    })
  );
  await assertSucceeds(
    db.runTransaction(async (tx) => {
      const wRef = db.collection("bcoin_wallets").doc(uid);
      const tId = `welcome_${uid}`;
      const tRef = wRef.collection("transactions").doc(tId);
      await tx.get(wRef);
      await tx.get(tRef);
      tx.set(wRef, {
        userId: uid,
        balance: 10,
        totalEarned: 10,
        totalSpent: 0,
        welcomeBonusClaimed: true,
        lastTxId: tId,
        createdAt: now,
        updatedAt: now,
      });
      tx.set(tRef, {
        id: tId,
        userId: uid,
        type: "welcome_bonus",
        amount: 10,
        direction: "credit",
        reason: "Welcome bonus for completing your Mini Match profile",
        balanceAfter: 10,
        referenceId: uid,
        createdAt: now,
      });
    })
  );

  // 7) Close & reopen: profile persists and re-login presence update does NOT overwrite memberId or completed state
  const reloaded = await assertSucceeds(db.collection("users").doc(uid).get());
  assert.strictEqual(reloaded.data().profileCompleted, true);
  assert.strictEqual(reloaded.data().memberId, memberId);
  assert.strictEqual(reloaded.data().profilePhotoUrls.length, 5);
  assert.strictEqual(reloaded.data().welcomeNotificationSent, true);
});

test("53. Profile creation & update security invariants remain strictly enforced", async () => {
  const uid = "secTestUser";
  const otherUid = "otherSecUser";
  const db = testEnv.authenticatedContext(uid).firestore();
  const otherDb = testEnv.authenticatedContext(otherUid).firestore();
  const now = new Date();
  const future = new Date(Date.now() + 86400_000);

  // Cannot create profile with non-null chatRestrictedUntil or non-empty chatRestrictionReason
  await assertFails(
    db.collection("users").doc(uid).set({
      userId: uid,
      displayName: "Bad",
      chatRestrictedUntil: future,
    })
  );
  await assertFails(
    db.collection("users").doc(uid).set({
      userId: uid,
      displayName: "Bad",
      chatRestrictionReason: "Self-assigned",
    })
  );

  // Cannot create profile with role=admin, isPremium=true, verificationStatus=verified, or >20 fcmTokens
  await assertFails(
    db.collection("users").doc(uid).set({ userId: uid, role: "admin" })
  );
  await assertFails(
    db.collection("users").doc(uid).set({ userId: uid, isPremium: true })
  );
  await assertFails(
    db.collection("users").doc(uid).set({ userId: uid, verificationStatus: "verified" })
  );
  await assertFails(
    db.collection("users").doc(uid).set({
      userId: uid,
      fcmTokens: Array.from({ length: 21 }, (_, k) => `tok_${k}`),
    })
  );

  // Seed a restricted user; owner CANNOT clear restriction even via full profile set(merge: true)
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(uid).set({
      userId: uid,
      role: "user",
      accountStatus: "active",
      chatRestrictedUntil: future,
      chatRestrictionReason: "Abusive message",
      updatedAt: now,
    });
  });
  await assertFails(
    db.collection("users").doc(uid).set({
      userId: uid,
      chatRestrictedUntil: null,
      chatRestrictionReason: "",
    }, { merge: true })
  );
  await assertFails(
    otherDb.collection("users").doc(uid).set({
      userId: uid,
      displayName: "Hijack",
    }, { merge: true })
  );

  // Legacy doc with accountStatus: null can be completed without error
  const legacyUid = "legacyNullStatusUser";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(legacyUid).set({
      userId: legacyUid,
      displayName: "Legacy User",
      accountStatus: null,
      memberId: "BD777888",
    });
  });
  const legacyDb = testEnv.authenticatedContext(legacyUid).firestore();
  await assertSucceeds(
    legacyDb.collection("users").doc(legacyUid).set({
      userId: legacyUid,
      memberId: "BD777888",
      publicUserId: "BD777888",
      displayName: "Legacy User",
      accountStatus: "active",
      profileCompleted: true,
      chatRestrictedUntil: null,
      chatRestrictionReason: "",
      updatedAt: now,
    }, { merge: true })
  );
});

// =============================================================================
// 54. Rewarded Ad Atomic +1 Bcoin Credits, Deduplication & Cooldown
// =============================================================================

test("54. Rewarded ad credits allow atomic +1 Bcoin with unique ad_<token>, enforce 10s cooldown, and block abuse", async () => {
  const rulesPkgPath = require.resolve("@firebase/rules-unit-testing");
  const firebaseCompat = require(require.resolve("firebase/compat/app", { paths: [rulesPkgPath] }));
  require(require.resolve("firebase/compat/firestore", { paths: [rulesPkgPath] }));
  const serverTimestamp = () => firebaseCompat.firestore.FieldValue.serverTimestamp();

  const uid = "rewardUser1";
  const otherUid = "rewardUser2";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb.collection("users").doc(uid).set({
      userId: uid,
      displayName: "Reward User",
      accountStatus: "active",
      profileCompleted: true,
    });
    await adminDb.collection("users").doc(otherUid).set({
      userId: otherUid,
      displayName: "Other User",
      accountStatus: "active",
      profileCompleted: true,
    });
  });

  const db = testEnv.authenticatedContext(uid).firestore();
  const otherDb = testEnv.authenticatedContext(otherUid).firestore();

  // 1. First rewarded ad creates wallet at balance=1, totalEarned=1, welcomeBonusClaimed=false
  const tx1 = "ad_session_11111111";
  const batch1 = db.batch();
  batch1.set(db.collection("bcoin_wallets").doc(uid), {
    userId: uid,
    balance: 1,
    totalEarned: 1,
    totalSpent: 0,
    welcomeBonusClaimed: false,
    lastTxId: tx1,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
  });
  batch1.set(db.collection("bcoin_wallets").doc(uid).collection("transactions").doc(tx1), {
    id: tx1,
    userId: uid,
    type: "rewarded_ad",
    amount: 1,
    direction: "credit",
    reason: "Rewarded Ad completed (Test)",
    balanceAfter: 1,
    referenceId: "session_11111111",
    createdAt: serverTimestamp(),
  });
  await assertSucceeds(batch1.commit());

  // 2. Duplicate replay of same ad_<token> is denied
  const replayBatch = db.batch();
  replayBatch.update(db.collection("bcoin_wallets").doc(uid), {
    balance: 2,
    totalEarned: 2,
    lastTxId: tx1,
    updatedAt: serverTimestamp(),
  });
  replayBatch.set(db.collection("bcoin_wallets").doc(uid).collection("transactions").doc(tx1), {
    id: tx1,
    userId: uid,
    type: "rewarded_ad",
    amount: 1,
    direction: "credit",
    reason: "Replay attempt",
    balanceAfter: 2,
    referenceId: "session_11111111",
    createdAt: serverTimestamp(),
  });
  await assertFails(replayBatch.commit());

  // 3. Back-to-back credit with new token within 10s cooldown is denied
  const txFast = "ad_session_22222222";
  const fastBatch = db.batch();
  fastBatch.update(db.collection("bcoin_wallets").doc(uid), {
    balance: 2,
    totalEarned: 2,
    lastTxId: txFast,
    updatedAt: serverTimestamp(),
  });
  fastBatch.set(db.collection("bcoin_wallets").doc(uid).collection("transactions").doc(txFast), {
    id: txFast,
    userId: uid,
    type: "rewarded_ad",
    amount: 1,
    direction: "credit",
    reason: "Rapid spam attempt",
    balanceAfter: 2,
    referenceId: "session_22222222",
    createdAt: serverTimestamp(),
  });
  await assertFails(fastBatch.commit());

  // 4. Cross-user rewarded_ad credit is denied
  const txCross = "ad_session_cross111";
  const crossBatch = otherDb.batch();
  crossBatch.update(otherDb.collection("bcoin_wallets").doc(uid), {
    balance: 2,
    totalEarned: 2,
    lastTxId: txCross,
    updatedAt: serverTimestamp(),
  });
  crossBatch.set(otherDb.collection("bcoin_wallets").doc(uid).collection("transactions").doc(txCross), {
    id: txCross,
    userId: uid,
    type: "rewarded_ad",
    amount: 1,
    direction: "credit",
    reason: "Cross-user attempt",
    balanceAfter: 2,
    referenceId: "session_cross111",
    createdAt: serverTimestamp(),
  });
  await assertFails(crossBatch.commit());

  // 5. Modifying or deleting rewarded_ad ledger entry is denied (immutable)
  await assertFails(
    db.collection("bcoin_wallets").doc(uid).collection("transactions").doc(tx1).update({
      amount: 100,
    })
  );
  await assertFails(
    db.collection("bcoin_wallets").doc(uid).collection("transactions").doc(tx1).delete()
  );

  // 6. Existing wallet (welcome bonus claimed, balance=10) accepts +1 rewarded_ad credit
  const uid2 = "rewardExistingUser";
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb.collection("users").doc(uid2).set({
      userId: uid2,
      displayName: "Existing User",
      accountStatus: "active",
      profileCompleted: true,
    });
    await adminDb.collection("bcoin_wallets").doc(uid2).set({
      userId: uid2,
      balance: 10,
      totalEarned: 10,
      totalSpent: 0,
      welcomeBonusClaimed: true,
      lastTxId: `welcome_${uid2}`,
      createdAt: new Date(Date.now() - 60_000),
      updatedAt: new Date(Date.now() - 60_000),
    });
  });

  const db2 = testEnv.authenticatedContext(uid2).firestore();

  // Self-credit of +5 via rewarded_ad must fail
  const txInflate = "ad_session_inflate1";
  const inflateBatch = db2.batch();
  inflateBatch.update(db2.collection("bcoin_wallets").doc(uid2), {
    balance: 15,
    totalEarned: 15,
    lastTxId: txInflate,
    updatedAt: serverTimestamp(),
  });
  inflateBatch.set(db2.collection("bcoin_wallets").doc(uid2).collection("transactions").doc(txInflate), {
    id: txInflate,
    userId: uid2,
    type: "rewarded_ad",
    amount: 5,
    direction: "credit",
    reason: "Inflated credit attempt",
    balanceAfter: 15,
    referenceId: "session_inflate1",
    createdAt: serverTimestamp(),
  });
  await assertFails(inflateBatch.commit());

  // Legitimate +1 rewarded_ad credit on existing wallet succeeds and preserves welcomeBonusClaimed=true
  const txValid = "ad_session_valid123";
  const validBatch = db2.batch();
  validBatch.update(db2.collection("bcoin_wallets").doc(uid2), {
    balance: 11,
    totalEarned: 11,
    lastTxId: txValid,
    updatedAt: serverTimestamp(),
  });
  validBatch.set(db2.collection("bcoin_wallets").doc(uid2).collection("transactions").doc(txValid), {
    id: txValid,
    userId: uid2,
    type: "rewarded_ad",
    amount: 1,
    direction: "credit",
    reason: "Rewarded Ad completed",
    balanceAfter: 11,
    referenceId: "session_valid123",
    createdAt: serverTimestamp(),
  });
  await assertSucceeds(validBatch.commit());

  const updatedWallet = await db2.collection("bcoin_wallets").doc(uid2).get();
  assert.strictEqual(updatedWallet.data().balance, 11);
  assert.strictEqual(updatedWallet.data().totalEarned, 11);
  assert.strictEqual(updatedWallet.data().welcomeBonusClaimed, true);

  // 7. After cooldown (>10s elapsed), second rewarded_ad credit succeeds
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("bcoin_wallets").doc(uid2).update({
      updatedAt: new Date(Date.now() - 15_000),
    });
  });
  const txSecond = "ad_session_second12";
  const secondBatch = db2.batch();
  secondBatch.update(db2.collection("bcoin_wallets").doc(uid2), {
    balance: 12,
    totalEarned: 12,
    lastTxId: txSecond,
    updatedAt: serverTimestamp(),
  });
  secondBatch.set(db2.collection("bcoin_wallets").doc(uid2).collection("transactions").doc(txSecond), {
    id: txSecond,
    userId: uid2,
    type: "rewarded_ad",
    amount: 1,
    direction: "credit",
    reason: "Second Rewarded Ad",
    balanceAfter: 12,
    referenceId: "session_second12",
    createdAt: serverTimestamp(),
  });
  await assertSucceeds(secondBatch.commit());
});

// =============================================================================
// 55. Trusted /users/{uid}.role == "admin" Permission Bypass (Scenarios A-I)
// =============================================================================

test("55. Firestore /users/{uid}.role == 'admin' bypasses mutual match safely while enforcing blocks, active status, and regular-user denials", async () => {
  const adminUid = "profileRoleAdmin";
  const suspendedAdminUid = "suspendedRoleAdmin";
  const regularUid = "regularCaller";
  const targetUid = "activeTarget";
  const suspendedTargetUid = "suspendedTarget";
  const blockedTargetUid = "blockedTarget";

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    // Admin ONLY via /users/{uid}.role == "admin" (no /admins doc, no custom claims)
    await db.collection("users").doc(adminUid).set({
      userId: adminUid,
      displayName: "Admin User",
      role: "admin",
      accountStatus: "active",
    });
    await db.collection("users").doc(suspendedAdminUid).set({
      userId: suspendedAdminUid,
      displayName: "Suspended Admin",
      role: "admin",
      accountStatus: "suspended",
    });
    await db.collection("users").doc(regularUid).set({
      userId: regularUid,
      displayName: "Regular User",
      role: "user",
      accountStatus: "active",
    });
    await db.collection("users").doc(targetUid).set({
      userId: targetUid,
      displayName: "Target User",
      role: "user",
      accountStatus: "active",
    });
    await db.collection("users").doc(suspendedTargetUid).set({
      userId: suspendedTargetUid,
      displayName: "Suspended Target",
      role: "user",
      accountStatus: "suspended",
    });
    await db.collection("users").doc(blockedTargetUid).set({
      userId: blockedTargetUid,
      displayName: "Blocked Target",
      role: "user",
      accountStatus: "active",
    });
    await db.collection("blocks").doc(`${blockedTargetUid}_${adminUid}`).set({
      blockerUid: blockedTargetUid,
      blockedUid: adminUid,
    });
  });

  const adminDb = testEnv.authenticatedContext(adminUid).firestore();
  const suspendedAdminDb = testEnv.authenticatedContext(suspendedAdminUid).firestore();
  const regularDb = testEnv.authenticatedContext(regularUid).firestore();

  // Scenario A: Verified role=='admin' messaging non-matched active user -> ALLOWED
  const adminMatchId = `admin_${adminUid}_${targetUid}`;
  await assertSucceeds(
    adminDb.collection("matches").doc(adminMatchId).set({
      id: adminMatchId,
      user1Id: adminUid,
      user2Id: targetUid,
      users: [adminUid, targetUid],
      lastMessage: "Hello from support",
    })
  );
  await assertSucceeds(
    adminDb.collection("matches").doc(adminMatchId).collection("messages").doc("msg1").set({
      id: "msg1",
      matchId: adminMatchId,
      senderId: adminUid,
      text: "How can we help?",
      status: "sent",
      deletedForEveryone: false,
    })
  );

  // Scenario B: Verified role=='admin' audio calling non-matched active user -> ALLOWED
  await assertSucceeds(
    adminDb.collection("calls").doc("adminVoiceCall1").set({
      callId: "adminVoiceCall1",
      callerUid: adminUid,
      receiverUid: targetUid,
      callType: "voice",
      status: "ringing",
      channelName: "chan_voice_admin_1",
      quotaConsumed: false,
      callConnected: false,
    })
  );

  // Scenario C: Verified role=='admin' video calling non-matched active user -> ALLOWED
  await assertSucceeds(
    adminDb.collection("calls").doc("adminVideoCall1").set({
      callId: "adminVideoCall1",
      callerUid: adminUid,
      receiverUid: targetUid,
      callType: "video",
      status: "ringing",
      channelName: "chan_video_admin_1",
      quotaConsumed: false,
      callConnected: false,
    })
  );

  // Scenario D: Regular user messaging non-matched user -> DENIED
  const fakeAdminMatchId = `admin_${regularUid}_${targetUid}`;
  await assertFails(
    regularDb.collection("matches").doc(fakeAdminMatchId).set({
      id: fakeAdminMatchId,
      user1Id: regularUid,
      user2Id: targetUid,
      users: [regularUid, targetUid],
      lastMessage: "Hi",
    })
  );
  const regularSortedMatchId = regularUid < targetUid ? `${regularUid}_${targetUid}` : `${targetUid}_${regularUid}`;
  await assertFails(
    regularDb.collection("matches").doc(regularSortedMatchId).set({
      id: regularSortedMatchId,
      user1Id: regularUid,
      user2Id: targetUid,
      users: [regularUid, targetUid],
      lastMessage: "Hi",
    })
  );

  // Scenario E: Regular user audio calling non-matched user -> DENIED
  await assertFails(
    regularDb.collection("calls").doc("regVoiceCall1").set({
      callId: "regVoiceCall1",
      callerUid: regularUid,
      receiverUid: targetUid,
      callType: "voice",
      status: "ringing",
      channelName: "chan_voice_reg_1",
      quotaConsumed: false,
      callConnected: false,
    })
  );

  // Scenario F: Regular user video calling non-matched user -> DENIED
  await assertFails(
    regularDb.collection("calls").doc("regVideoCall1").set({
      callId: "regVideoCall1",
      callerUid: regularUid,
      receiverUid: targetUid,
      callType: "video",
      status: "ringing",
      channelName: "chan_video_reg_1",
      quotaConsumed: false,
      callConnected: false,
    })
  );

  // Scenario G: Regular user accessing admin data -> DENIED
  await assertFails(regularDb.collection("admin_stats").doc("daily").get());
  await assertFails(regularDb.collection("admin_audit_logs").doc("a1").get());

  // Scenario H: Verified role=='admin' accessing admin data -> ALLOWED
  await assertSucceeds(adminDb.collection("admin_stats").doc("daily").get());
  await assertSucceeds(adminDb.collection("users").doc(targetUid).get());

  // Scenario I: Regular user attempting to impersonate an admin -> DENIED
  await assertFails(
    regularDb.collection("users").doc(regularUid).update({ role: "admin" })
  );
  await assertFails(
    regularDb.collection("matches").doc(adminMatchId).collection("messages").doc("spoofMsg").set({
      id: "spoofMsg",
      matchId: adminMatchId,
      senderId: adminUid,
      text: "Impersonated",
      status: "sent",
      deletedForEveryone: false,
    })
  );

  // Safety checks: Suspended admin, suspended target, and blocked target -> DENIED
  await assertFails(
    suspendedAdminDb.collection("calls").doc("suspAdminCall").set({
      callId: "suspAdminCall",
      callerUid: suspendedAdminUid,
      receiverUid: targetUid,
      callType: "voice",
      status: "ringing",
      channelName: "chan_susp_admin",
      quotaConsumed: false,
      callConnected: false,
    })
  );
  await assertFails(
    adminDb.collection("calls").doc("toSuspTarget").set({
      callId: "toSuspTarget",
      callerUid: adminUid,
      receiverUid: suspendedTargetUid,
      callType: "voice",
      status: "ringing",
      channelName: "chan_to_susp",
      quotaConsumed: false,
      callConnected: false,
    })
  );
  await assertFails(
    adminDb.collection("calls").doc("toBlockedTarget").set({
      callId: "toBlockedTarget",
      callerUid: adminUid,
      receiverUid: blockedTargetUid,
      callType: "voice",
      status: "ringing",
      channelName: "chan_to_blocked",
      quotaConsumed: false,
      callConnected: false,
    })
  );
  await assertFails(
    adminDb.collection("matches").doc(`admin_${adminUid}_${blockedTargetUid}`).set({
      id: `admin_${adminUid}_${blockedTargetUid}`,
      user1Id: adminUid,
      user2Id: blockedTargetUid,
      users: [adminUid, blockedTargetUid],
      lastMessage: "Should be blocked",
    })
  );
});

// =============================================================================
// 56. Authoritative /public_profiles/{userId} Read Rules (Deleted / Disabled)
// =============================================================================

test("56. /public_profiles/{userId} allow get enforces authoritative /users/{userId} existence and active status", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();

    // 1. Existing active user + active public profile
    await db.collection("users").doc("activeUser").set({
      userId: "activeUser",
      displayName: "Active User",
      role: "user",
      accountStatus: "active",
      profileCompleted: true,
    });
    await db.collection("public_profiles").doc("activeUser").set({
      userId: "activeUser",
      displayName: "Active User",
      accountStatus: "active",
      profileCompleted: true,
    });

    // 2. Deleted user document with stale active public profile
    await db.collection("public_profiles").doc("deletedUser").set({
      userId: "deletedUser",
      displayName: "Deleted User",
      accountStatus: "active",
      profileCompleted: true,
    });

    // 3. Suspended user document with stale active public profile
    await db.collection("users").doc("suspendedUser").set({
      userId: "suspendedUser",
      displayName: "Suspended User",
      role: "user",
      accountStatus: "suspended",
      profileCompleted: true,
    });
    await db.collection("public_profiles").doc("suspendedUser").set({
      userId: "suspendedUser",
      displayName: "Suspended User",
      accountStatus: "active",
      profileCompleted: true,
    });

    // 4. Banned user document + banned public profile
    await db.collection("users").doc("bannedUser").set({
      userId: "bannedUser",
      displayName: "Banned User",
      role: "user",
      accountStatus: "banned",
      profileCompleted: true,
    });
    await db.collection("public_profiles").doc("bannedUser").set({
      userId: "bannedUser",
      displayName: "Banned User",
      accountStatus: "banned",
      profileCompleted: true,
    });

    // 5. Active user document with stale suspended public profile
    await db.collection("users").doc("publicDisabledOnly").set({
      userId: "publicDisabledOnly",
      displayName: "Public Disabled",
      role: "user",
      accountStatus: "active",
      profileCompleted: true,
    });
    await db.collection("public_profiles").doc("publicDisabledOnly").set({
      userId: "publicDisabledOnly",
      displayName: "Public Disabled",
      accountStatus: "suspended",
      profileCompleted: true,
    });

    // 6. Regular authenticated viewer & verified admins
    await db.collection("users").doc("regularViewer").set({
      userId: "regularViewer",
      displayName: "Viewer",
      role: "user",
      accountStatus: "active",
    });
    await db.collection("users").doc("roleAdmin").set({
      userId: "roleAdmin",
      displayName: "Role Admin",
      role: "admin",
      accountStatus: "active",
    });
    await db.collection("admins").doc("allowlistAdmin").set({
      active: true,
      role: "super_admin",
    });
    await db.collection("users").doc("suspendedRoleAdmin").set({
      userId: "suspendedRoleAdmin",
      displayName: "Suspended Admin",
      role: "admin",
      accountStatus: "suspended",
    });
  });

  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const viewerDb = testEnv.authenticatedContext("regularViewer").firestore();
  const deletedOwnerDb = testEnv.authenticatedContext("deletedUser").firestore();
  const suspendedOwnerDb = testEnv.authenticatedContext("suspendedUser").firestore();
  const bannedOwnerDb = testEnv.authenticatedContext("bannedUser").firestore();
  const claimAdminDb = testEnv.authenticatedContext("claimAdmin", { role: "admin" }).firestore();
  const roleAdminDb = testEnv.authenticatedContext("roleAdmin").firestore();
  const allowlistAdminDb = testEnv.authenticatedContext("allowlistAdmin").firestore();
  const suspendedRoleAdminDb = testEnv.authenticatedContext("suspendedRoleAdmin").firestore();

  // Unauthenticated user: denied on get (active, deleted, disabled) and list
  await assertFails(unauthDb.collection("public_profiles").doc("activeUser").get());
  await assertFails(unauthDb.collection("public_profiles").doc("deletedUser").get());
  await assertFails(unauthDb.collection("public_profiles").doc("suspendedUser").get());
  await assertFails(unauthDb.collection("public_profiles").doc("bannedUser").get());
  await assertFails(unauthDb.collection("public_profiles").get());

  // Regular authenticated user: allowed active, denied deleted/disabled/missing
  await assertSucceeds(viewerDb.collection("public_profiles").doc("activeUser").get());
  await assertFails(viewerDb.collection("public_profiles").doc("deletedUser").get());
  await assertFails(viewerDb.collection("public_profiles").doc("suspendedUser").get());
  await assertFails(viewerDb.collection("public_profiles").doc("bannedUser").get());
  await assertFails(viewerDb.collection("public_profiles").doc("publicDisabledOnly").get());
  await assertFails(viewerDb.collection("public_profiles").doc("nonExistentUser").get());

  // Regular authenticated user: Discover query (allow list) remains evaluable
  await assertSucceeds(
    viewerDb.collection("public_profiles")
      .where("accountStatus", "==", "active")
      .where("profileCompleted", "==", true)
      .get()
  );

  // Profile owners: retain get access to own doc for self-healing/cleanup
  await assertSucceeds(deletedOwnerDb.collection("public_profiles").doc("deletedUser").get());
  await assertSucceeds(suspendedOwnerDb.collection("public_profiles").doc("suspendedUser").get());
  await assertSucceeds(bannedOwnerDb.collection("public_profiles").doc("bannedUser").get());

  // Verified admins (custom claim, /admins allowlist, and active /users/{uid}.role == 'admin'): allowed
  for (const adminDb of [claimAdminDb, roleAdminDb, allowlistAdminDb]) {
    await assertSucceeds(adminDb.collection("public_profiles").doc("activeUser").get());
    await assertSucceeds(adminDb.collection("public_profiles").doc("deletedUser").get());
    await assertSucceeds(adminDb.collection("public_profiles").doc("suspendedUser").get());
    await assertSucceeds(adminDb.collection("public_profiles").doc("bannedUser").get());
    await assertSucceeds(adminDb.collection("public_profiles").doc("publicDisabledOnly").get());
  }

  // Suspended admin: loses admin privilege and is denied deleted/disabled profiles
  await assertSucceeds(suspendedRoleAdminDb.collection("public_profiles").doc("activeUser").get());
  await assertFails(suspendedRoleAdminDb.collection("public_profiles").doc("deletedUser").get());
  await assertFails(suspendedRoleAdminDb.collection("public_profiles").doc("suspendedUser").get());
  await assertFails(suspendedRoleAdminDb.collection("public_profiles").doc("bannedUser").get());
});





