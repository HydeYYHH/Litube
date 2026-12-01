package com.hhst.youtubelite.extractor

import androidx.test.platform.app.InstrumentationRegistry
import com.liskovsoft.youtubeapi.videoinfo.V2.ActionAttestationChallenge
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ActionAttestationAndroidTest {
    @Test fun theBundledBotGuardAdapterUsesTheWriteChallengeBinding() {
        val provider = AndroidActionAttestationProvider(
            InstrumentationRegistry.getInstrumentation().targetContext, HeavyJsGate(), { it == 31L },
        )
        val interpreter = """
            globalThis.trayride={a:function(program,ready){
              ready(function(done,args){done(JSON.stringify({program:program,binding:args[0]}))},
                function(){},function(){},function(){});
              return [function(){return 'unused'}];
            }};
        """.trimIndent()
        val result = provider.snapshot(ActionAttestationChallenge(
            "controlled-program", "trayride", interpreter,
            mapOf("atr_challenge" to "controlled-operation-binding"), "Mozilla/5.0", 31,
        ))
        val response = JSONObject(result)
        assertEquals("controlled-program", response.getString("program"))
        assertEquals("controlled-operation-binding", response.getJSONObject("binding").getString("atr_challenge"))
        assertEquals(1, response.getJSONObject("binding").length())
    }
}
