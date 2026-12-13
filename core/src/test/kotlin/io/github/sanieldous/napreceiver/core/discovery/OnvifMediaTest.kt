package io.github.sanieldous.napreceiver.core.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnvifMediaTest {

    @Test
    fun `the sign-in is the digest of the standard and never holds the password`() {
        // The example values of the WS-Security UsernameToken profile, as used by the ONVIF guide.
        val nonce = java.util.Base64.getDecoder().decode("LKqI6G/AikKCQrN0zqZFlg==")
        val signIn = OnvifMedia.signIn("admin", "userpassword", nonce, "2010-09-16T07:50:45Z")
        assertTrue("tuOSpGlFlIXsozq4HFNeeGeFLEI=" in signIn, signIn)
        assertTrue("<wsse:Username>admin</wsse:Username>" in signIn)
        assertTrue("LKqI6G/AikKCQrN0zqZFlg==" in signIn)
        assertTrue("2010-09-16T07:50:45Z" in signIn)
        assertFalse("userpassword" in signIn)
    }

    @Test
    fun `without a user name there is no sign-in`() {
        assertEquals("", OnvifMedia.signIn("", "secret", ByteArray(16), "2026-12-11T20:15:00Z"))
    }

    @Test
    fun `names with special characters cannot break the request`() {
        val signIn = OnvifMedia.signIn("a<b>&\"c'", "p", ByteArray(16), "2026-12-11T20:15:00Z")
        assertTrue("<wsse:Username>a&lt;b&gt;&amp;&quot;c&apos;</wsse:Username>" in signIn)
        val request = OnvifMedia.streamUri("", "x</trt:ProfileToken><evil/>")
        assertTrue("<trt:ProfileToken>x&lt;/trt:ProfileToken&gt;&lt;evil/&gt;</trt:ProfileToken>" in request)
    }

    @Test
    fun `the requests name what they ask for and carry the sign-in in the header`() {
        assertTrue("GetCapabilities" in OnvifMedia.capabilities())
        assertTrue("<e:Header></e:Header>" in OnvifMedia.capabilities())
        assertTrue("<e:Header>SIGN</e:Header>" in OnvifMedia.profiles("SIGN"))
        assertTrue("GetProfiles" in OnvifMedia.profiles(""))
        val uri = OnvifMedia.streamUri("SIGN", "profile_1")
        assertTrue("<trt:ProfileToken>profile_1</trt:ProfileToken>" in uri)
        assertTrue("RTSP" in uri)
    }

    @Test
    fun `the media service is found among the capabilities`() {
        val answer = """<SOAP-ENV:Envelope><SOAP-ENV:Body><tds:GetCapabilitiesResponse><tds:Capabilities>
            <tt:Device><tt:XAddr>http://192.0.2.10:2020/onvif/device_service</tt:XAddr></tt:Device>
            <tt:Media><tt:XAddr>http://192.0.2.10:2020/onvif/service</tt:XAddr>
              <tt:StreamingCapabilities><tt:RTP_TCP>true</tt:RTP_TCP></tt:StreamingCapabilities></tt:Media>
            </tds:Capabilities></tds:GetCapabilitiesResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>"""
        assertEquals("http://192.0.2.10:2020/onvif/service", OnvifMedia.mediaAddress(answer))
        assertNull(OnvifMedia.mediaAddress("<Envelope><Body><Fault/></Body></Envelope>"))
        assertNull(OnvifMedia.mediaAddress("<tt:Media><tt:XAddr>ftp://192.0.2.10/</tt:XAddr></tt:Media>"))
    }

    private val profiles = """<SOAP-ENV:Envelope><SOAP-ENV:Body><trt:GetProfilesResponse>
        <trt:Profiles fixed="true" token="profile_1"><tt:Name>mainStream</tt:Name>
          <tt:VideoSourceConfiguration token="vsconf"><tt:Name>vsconf</tt:Name>
            <tt:Bounds x="0" y="0" width="1920" height="1080"/></tt:VideoSourceConfiguration>
          <tt:VideoEncoderConfiguration token="main"><tt:Name>VideoEncoder_1</tt:Name><tt:Encoding>H264</tt:Encoding>
            <tt:Resolution><tt:Width>1920</tt:Width><tt:Height>1080</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
        </trt:Profiles>
        <trt:Profiles token="profile_2" fixed="true"><tt:Name>minor&amp;Stream</tt:Name>
          <tt:VideoEncoderConfiguration token="minor"><tt:Name>VideoEncoder_2</tt:Name>
            <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
        </trt:Profiles>
        <trt:Profiles token="audio_only"><tt:Name>sound</tt:Name></trt:Profiles>
        </trt:GetProfilesResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>"""

    @Test
    fun `profiles give token, name and picture size`() {
        assertEquals(
            listOf(
                OnvifProfile("profile_1", "mainStream", 1920, 1080, videoEncoding = "H264"),
                OnvifProfile("profile_2", "minor&Stream", 640, 360),
                OnvifProfile("audio_only", "sound"),
            ),
            OnvifMedia.profilesOf(profiles),
        )
    }

    // Modelled on the answer of a camera with three profiles (issue #132): two H.264 streams with
    // sound, and a JPEG stream without an audio encoder.
    private val threeProfiles = """<SOAP-ENV:Envelope><SOAP-ENV:Body><trt:GetProfilesResponse>
        <trt:Profiles fixed="true" token="profile_1"><tt:Name>mainStream</tt:Name>
          <tt:VideoEncoderConfiguration token="main"><tt:Name>VideoEncoder_1</tt:Name><tt:Encoding>H264</tt:Encoding>
            <tt:Resolution><tt:Width>2304</tt:Width><tt:Height>1296</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
          <tt:AudioSourceConfiguration token="audio_src"><tt:Name>AudioSource</tt:Name></tt:AudioSourceConfiguration>
          <tt:AudioEncoderConfiguration token="audio_enc"><tt:Name>AudioEncoder</tt:Name><tt:Encoding>G711</tt:Encoding></tt:AudioEncoderConfiguration>
        </trt:Profiles>
        <trt:Profiles fixed="true" token="profile_2"><tt:Name>minorStream</tt:Name>
          <tt:VideoEncoderConfiguration token="minor"><tt:Name>VideoEncoder_2</tt:Name><tt:Encoding>H264</tt:Encoding>
            <tt:Resolution><tt:Width>1280</tt:Width><tt:Height>720</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
          <tt:AudioEncoderConfiguration token="audio_enc"><tt:Name>AudioEncoder</tt:Name><tt:Encoding>G711</tt:Encoding></tt:AudioEncoderConfiguration>
        </trt:Profiles>
        <trt:Profiles fixed="true" token="profile_3"><tt:Name>jpegStream</tt:Name>
          <tt:VideoEncoderConfiguration token="jpeg"><tt:Name>VideoEncoder_3</tt:Name><tt:Encoding>JPEG</tt:Encoding>
            <tt:Resolution><tt:Width>640</tt:Width><tt:Height>360</tt:Height></tt:Resolution></tt:VideoEncoderConfiguration>
        </trt:Profiles>
        </trt:GetProfilesResponse></SOAP-ENV:Body></SOAP-ENV:Envelope>"""

    @Test
    fun `profiles announce their video encoding and whether they have sound`() {
        assertEquals(
            listOf(
                OnvifProfile("profile_1", "mainStream", 2304, 1296, videoEncoding = "H264", announcesAudio = true),
                OnvifProfile("profile_2", "minorStream", 1280, 720, videoEncoding = "H264", announcesAudio = true),
                OnvifProfile("profile_3", "jpegStream", 640, 360, videoEncoding = "JPEG", announcesAudio = false),
            ),
            OnvifMedia.profilesOf(threeProfiles),
        )
        // The encoding of the sound is not taken for that of the picture.
        val audioOnly = "<trt:Profiles token=\"a\"><tt:AudioEncoderConfiguration><tt:Encoding>G711</tt:Encoding></tt:AudioEncoderConfiguration></trt:Profiles>"
        assertEquals(OnvifProfile("a", "", videoEncoding = "", announcesAudio = true), OnvifMedia.profilesOf(audioOnly).single())
        // A name that is no encoding is not believed.
        val odd = "<trt:Profiles token=\"o\"><tt:VideoEncoderConfiguration><tt:Encoding>H264 &lt;x&gt;</tt:Encoding></tt:VideoEncoderConfiguration></trt:Profiles>"
        assertEquals("", OnvifMedia.profilesOf(odd).single().videoEncoding)
    }

    @Test
    fun `an answer without profiles or with far too many is handled`() {
        assertEquals(emptyList(), OnvifMedia.profilesOf("<Envelope/>"))
        assertEquals(emptyList(), OnvifMedia.profilesOf("<trt:Profiles fixed=\"true\"><tt:Name>no token</tt:Name></trt:Profiles>"))
        val many = (1..100).joinToString("") { "<trt:Profiles token=\"p$it\"><tt:Name>n</tt:Name></trt:Profiles>" }
        assertEquals(OnvifMedia.MAX_PROFILES, OnvifMedia.profilesOf(many).size)
    }

    @Test
    fun `the stream address is read and only an RTSP address is taken`() {
        fun answer(uri: String) = "<trt:GetStreamUriResponse><trt:MediaUri><tt:Uri>$uri</tt:Uri>" +
            "<tt:InvalidAfterConnect>false</tt:InvalidAfterConnect></trt:MediaUri></trt:GetStreamUriResponse>"
        assertEquals("rtsp://192.0.2.10:554/stream1", OnvifMedia.streamUriOf(answer("rtsp://192.0.2.10:554/stream1")))
        assertEquals("rtsp://192.0.2.10/a?b=1&c=2", OnvifMedia.streamUriOf(answer(" rtsp://192.0.2.10/a?b=1&amp;c=2 ")))
        assertNull(OnvifMedia.streamUriOf(answer("http://192.0.2.10/stream1")))
        assertNull(OnvifMedia.streamUriOf(answer("rtsp://192.0.2.10/a b")))
        assertNull(OnvifMedia.streamUriOf("<Fault/>"))
        assertNull(OnvifMedia.streamUriOf(answer("rtsp://192.0.2.10/" + "a".repeat(600))))
        assertNull(OnvifMedia.streamUriOf(answer("rtsp://192.0.2.10/a\u202Eb")))
    }

    @Test
    fun `a refused sign-in is told apart from other failures`() {
        assertTrue(OnvifMedia.isSignInRefused(401, ""))
        assertTrue(OnvifMedia.isSignInRefused(400, "<env:Subcode><env:Value>ter:NotAuthorized</env:Value></env:Subcode>"))
        assertTrue(OnvifMedia.isSignInRefused(500, "<wsse:FailedAuthentication/>"))
        assertFalse(OnvifMedia.isSignInRefused(500, "<ter:ActionNotSupported/>"))
        assertFalse(OnvifMedia.isSignInRefused(200, profiles))
    }

    @Test
    fun `overlong answers are not read`() {
        val long = profiles + " ".repeat(OnvifMedia.MAX_ANSWER_CHARS)
        assertEquals(emptyList(), OnvifMedia.profilesOf(long))
        assertNull(OnvifMedia.streamUriOf(long))
        assertNull(OnvifMedia.mediaAddress(long))
    }
}
