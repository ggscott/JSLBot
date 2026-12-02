// Install explicitly in the root. Capture is read-only; text writes require an authenticated explicit request.
integer CHANNEL = -782190;
key BOT = NULL_KEY;
key OWNER = NULL_KEY;
string STARTUP_TOKEN = "";
string request;
integer currentLink;
integer count;
string payload;
integer part;
integer total;
integer chunkSize;
integer listenerHandle;
float diagnosticUntil;
float diagnosticNext;
integer diagnosticFrames;
integer diagnosticSequence;
integer diagnosticEntered;
integer rejectedSource;
integer rejectedOwner;
integer rejectedProtocol;
integer rejectedRoot;
integer rejectedToken;
integer rejectedAction;
integer diagnosticAccepted;

key rootKey() {
    if (llGetLinkNumber() == 0) return llGetKey();
    return llGetLinkKey(1);
}
integer boundedIncrement(integer value) {
    if (value < 255) return value + 1;
    return value;
}
integer diagnosticsActive() {
    return diagnosticUntil > 0.0 && llGetTime() < diagnosticUntil;
}
diagnosticReply(string message) {
    if (llGetOwner() == BOT && diagnosticFrames < 64) {
        ++diagnosticFrames;
        llOwnerSay(message);
    }
}
diagnosticSummary(integer active) {
    if (llStringLength(STARTUP_TOKEN) != 36) return;
    string enabled = JSON_FALSE;
    if (active) enabled = JSON_TRUE;
    ++diagnosticSequence;
    diagnosticReply("JSLPRIMDIAG|" + STARTUP_TOKEN + "|" +
        llList2Json(JSON_OBJECT, ["root", rootKey(), "sequence", diagnosticSequence,
            "channel", CHANNEL, "active", enabled, "entered", diagnosticEntered,
            "sourceRejected", rejectedSource, "ownerRejected", rejectedOwner,
            "protocolRejected", rejectedProtocol, "rootRejected", rejectedRoot,
            "tokenRejected", rejectedToken, "actionRejected", rejectedAction,
            "accepted", diagnosticAccepted]));
}
requestDiagnostic(string token, string stage, integer enabled) {
    if (enabled) diagnosticReply("JSLPRIM|" + token + "|listen|" + stage);
}

key linkKey(integer link) {
    if (link == 1 && llGetNumberOfPrims() == 1) return llGetKey();
    return llGetLinkKey(link);
}
privateReply(string message) {
    if (llGetOwner() == BOT && llGetOwner() == OWNER) llOwnerSay(message);
}
sendMetadata(string token, string kind) {
    privateReply("JSLPRIM|" + token + "|" + kind + "|" +
        llList2Json(JSON_OBJECT, ["root", rootKey(), "wearer", BOT,
                                 "attachmentPoint", llGetAttached(), "count", llGetNumberOfPrims()]));
}

string vectorJSON(vector v) {
    return llList2Json(JSON_OBJECT, ["x", v.x, "y", v.y, "z", v.z]);
}
string rotationJSON(rotation r) {
    return llList2Json(JSON_OBJECT, ["x", r.x, "y", r.y, "z", r.z, "w", r.s]);
}
string primJSON(integer link) {
    integer queryLink = link;
    if (llGetLinkNumber() == 0) queryLink = LINK_THIS;
    list values = llGetLinkPrimitiveParams(queryLink, [PRIM_NAME, PRIM_DESC, PRIM_POS_LOCAL,
                                                PRIM_ROT_LOCAL, PRIM_SIZE, PRIM_TEXT]);
    integer faces = llGetLinkNumberOfSides(queryLink);
    list faceJSON = [];
    integer face;
    for (face = 0; face < faces; ++face) {
        list p = llGetLinkPrimitiveParams(queryLink, [PRIM_TEXTURE, face, PRIM_COLOR, face,
                                               PRIM_GLOW, face, PRIM_FULLBRIGHT, face]);
        vector repeat = llList2Vector(p, 1);
        vector offset = llList2Vector(p, 2);
        faceJSON += [llList2Json(JSON_OBJECT, ["face", face, "texture", llList2Key(p, 0),
                     "repeatU", repeat.x, "repeatV", repeat.y, "offsetU", offset.x, "offsetV", offset.y,
                     "rotation", llList2Float(p, 3), "colour", vectorJSON(llList2Vector(p, 4)),
                     "alpha", llList2Float(p, 5), "glow", llList2Float(p, 6),
                     "fullbright", JSON_FALSE])];
        // LSL JSON boolean constants must be used instead of integer 0/1.
        string last = llList2String(faceJSON, -1);
        string bright = JSON_FALSE;
        if (llList2Integer(p, 7)) bright = JSON_TRUE;
        faceJSON = llListReplaceList(faceJSON, [llJsonSetValue(last, ["fullbright"], bright)], -1, -1);
    }
    string text = llList2Json(JSON_OBJECT, ["value", llList2String(values, 5),
                  "colour", vectorJSON(llList2Vector(values, 6)), "alpha", llList2Float(values, 7)]);
    return llList2Json(JSON_OBJECT, ["link", link, "uuid", linkKey(link),
           "name", llList2String(values, 0), "description", llList2String(values, 1),
           "position", vectorJSON(llList2Vector(values, 2)), "rotation", rotationJSON(llList2Rot(values, 3)),
           "scale", vectorJSON(llList2Vector(values, 4)), "faceCount", faces,
           "faces", llList2Json(JSON_ARRAY, faceJSON), "text", text]);
}
default {
    state_entry() {
        if (BOT == NULL_KEY) BOT = llGetOwner();
        if (OWNER == NULL_KEY) OWNER = llGetOwner();
        BOT = (key)llToLower((string)BOT);
        OWNER = (key)llToLower((string)OWNER);
        if (llGetOwner() != BOT || llGetOwner() != OWNER) return;
        key speaker = BOT;
        if (llStringLength(STARTUP_TOKEN) == 36) {
            // Temporarily observe rejected senders; the original authorization checks remain below.
            speaker = NULL_KEY;
            diagnosticUntil = llGetTime() + 120.0;
            diagnosticNext = llGetTime() + 5.0;
            llSetTimerEvent(0.25);
        }
        listenerHandle = llListen(CHANNEL, "", speaker, "");
        if (llStringLength(STARTUP_TOKEN) == 36) sendMetadata(STARTUP_TOKEN, "ready");
        if (diagnosticsActive()) diagnosticSummary(TRUE);
    }
    on_rez(integer start) { llResetScript(); }
    changed(integer changes) {
        if (changes & CHANGED_OWNER) llResetScript();
        if (changes & CHANGED_LINK) {
            request = "";
            if (diagnosticUntil == 0.0) llSetTimerEvent(0.0);
        }
    }
    listen(integer channel, string name, key id, string message) {
        list fields = llParseStringKeepNulls(message, ["|"], []);
        string token = llList2String(fields, 1);
        integer diagnostic = diagnosticsActive();
        integer tokenValid = FALSE;
        if (llStringLength(token) == 36) {
            if ((key)token) tokenValid = TRUE;
        }
        integer correlate = diagnostic && id == BOT && tokenValid;
        if (diagnostic) diagnosticEntered = boundedIncrement(diagnosticEntered);
        requestDiagnostic(token, "entered", correlate);
        if (id != BOT) {
            if (diagnostic) rejectedSource = boundedIncrement(rejectedSource);
            return;
        }
        if (llGetOwner() != OWNER) {
            if (diagnostic) rejectedOwner = boundedIncrement(rejectedOwner);
            requestDiagnostic(token, "reject_owner", correlate);
            return;
        }
        if (llList2String(fields, 0) != "JSLPRIM") {
            if (diagnostic) rejectedProtocol = boundedIncrement(rejectedProtocol);
            requestDiagnostic(token, "reject_protocol", correlate);
            return;
        }
        if (llList2Key(fields, 3) != rootKey()) {
            if (diagnostic) rejectedRoot = boundedIncrement(rejectedRoot);
            requestDiagnostic(token, "reject_root", correlate);
            return;
        }
        if (llStringLength(token) != 36) {
            if (diagnostic) rejectedToken = boundedIncrement(rejectedToken);
            return;
        }
        string action = llList2String(fields, 2);
        if (action != "probe" && action != "capture" && action != "text" && action != "bindings") {
            if (diagnostic) rejectedAction = boundedIncrement(rejectedAction);
            requestDiagnostic(token, "reject_action", correlate);
            return;
        }
        if (diagnostic) diagnosticAccepted = boundedIncrement(diagnosticAccepted);
        requestDiagnostic(token, "accepted", correlate);
        if (action == "probe") {
            sendMetadata(token, "meta");
            return;
        }
        if (action == "bindings") {
            integer n = llGetNumberOfPrims();
            list bindings = [];
            integer i;
            for (i = 1; i <= n; ++i) {
                integer queryLink = i;
                if (llGetLinkNumber() == 0) queryLink = LINK_THIS;
                bindings += [(string)linkKey(i) + ":" + (string)llGetLinkNumberOfSides(queryLink)];
            }
            string data = llDumpList2String(bindings, ",");
            integer size = 500;
            integer parts = (llStringLength(data) + size - 1) / size;
            for (i = 0; i < parts; ++i) {
                privateReply("JSLBIND|" + token + "|" + (string)i + "|" + (string)parts + "|" +
                    llGetSubString(data, i * size, (i + 1) * size - 1));
            }
            return;
        }
        if (action == "text") {
            string json = llDumpList2String(llList2List(fields, 4, -1), "|");
            integer link = (integer)llJsonGetValue(json, ["link"]);
            string error = "";
            if (link < 1 || link > llGetNumberOfPrims() ||
                linkKey(link) != (key)llJsonGetValue(json, ["uuid"])) error = "UUID/link mismatch";
            if (error == "") {
                vector colour = <(float)llJsonGetValue(json, ["text", "colour", "x"]),
                                 (float)llJsonGetValue(json, ["text", "colour", "y"]),
                                 (float)llJsonGetValue(json, ["text", "colour", "z"])>;
                integer queryLink = link;
                if (llGetLinkNumber() == 0) queryLink = LINK_THIS;
                llSetLinkPrimitiveParamsFast(queryLink, [PRIM_TEXT, llJsonGetValue(json, ["text", "value"]),
                    colour, (float)llJsonGetValue(json, ["text", "alpha"])]);
            }
            privateReply("JSLPRIMWRITE|" + token + "|" + error);
            return;
        }
        if (action != "capture") return;
        request = token;
        count = llGetNumberOfPrims();
        currentLink = 1;
        payload = "";
        sendMetadata(request, "meta");
        llSetTimerEvent(0.25);
    }
    timer() {
        if (diagnosticUntil > 0.0) {
            if (!diagnosticsActive()) {
                diagnosticSummary(FALSE);
                diagnosticUntil = 0.0;
                llListenRemove(listenerHandle);
                listenerHandle = llListen(CHANNEL, "", BOT, "");
            } else if (llGetTime() >= diagnosticNext) {
                diagnosticSummary(TRUE);
                diagnosticNext = llGetTime() + 5.0;
            }
        }
        if (request == "") {
            if (!diagnosticsActive()) llSetTimerEvent(0.0);
            return;
        }
        if (payload == "") {
            if (currentLink > count) {
                request = "";
                if (!diagnosticsActive()) llSetTimerEvent(0.0);
                return;
            }
            payload = primJSON(currentLink);
            part = 0;
            chunkSize = 600;
            integer start;
            integer fits = FALSE;
            while (!fits) {
                fits = TRUE;
                for (start = 0; start < llStringLength(payload); start += chunkSize) {
                    if (llStringLength(llStringToBase64(llGetSubString(payload, start, start + chunkSize - 1))) > 1100)
                        fits = FALSE;
                }
                if (!fits) chunkSize /= 2;
            }
            total = (llStringLength(payload) + chunkSize - 1) / chunkSize;
        }
        privateReply("JSLPRIM|" + request + "|data|" + (string)currentLink +
            "|" + (string)part + "|" + (string)total + "|" + llGetSubString(payload, part * chunkSize, part * chunkSize + chunkSize - 1));
        ++part;
        if (part >= total) { payload = ""; ++currentLink; }
    }
}
