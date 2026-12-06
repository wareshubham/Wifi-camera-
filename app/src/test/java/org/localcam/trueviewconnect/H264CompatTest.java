package org.localcam.trueviewconnect;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
public class H264CompatTest {
    @Test public void videoWithoutFmtp()throws Exception{
        H264Compat.Video v=H264Compat.selectVideo("v=0\r\na=control:*\r\nm=audio 0 RTP/AVP 97\r\na=rtpmap:97 MPEG4-GENERIC/48000/2\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\na=control:trackID=1\r\n");
        assertEquals(96,v.payload);assertEquals("trackID=1",v.control);assertNull(v.sps);
    }
    @Test(expected=IOException.class) public void rejectSrtp()throws Exception{
        H264Compat.selectVideo("m=video 0 RTP/SAVP 96\r\na=rtpmap:96 H264/90000\r\na=control:video\r\n");
    }
    private static byte[] packet(int seq,int ts,boolean marker,byte... nal){
        byte[] b=new byte[12+nal.length];b[0]=(byte)0x80;b[1]=(byte)(96|(marker?128:0));b[2]=(byte)(seq>>8);b[3]=(byte)seq;b[6]=(byte)(ts>>8);b[7]=(byte)ts;System.arraycopy(nal,0,b,12,nal.length);return b;
    }
    @Test public void inBandParameterSetsAndKeyframe()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,96);
        assertNull(a.accept(packet(1,10,false,(byte)0x67, (byte)1)));
        assertNull(a.accept(packet(2,10,false,(byte)0x68, (byte)2)));
        H264Compat.Frame f=a.accept(packet(3,10,true,(byte)0x65,(byte)3));
        assertNotNull(f);assertTrue(f.key);assertArrayEquals(new byte[]{0x67,1},a.sps);assertArrayEquals(new byte[]{0x68,2},a.pps);
    }
    @Test public void fragmentationReassembles()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,96);
        assertNull(a.accept(packet(1,10,false,(byte)0x7c,(byte)0x85,(byte)1)));
        H264Compat.Frame f=a.accept(packet(2,10,true,(byte)0x7c,(byte)0x45,(byte)2));
        assertNotNull(f);assertArrayEquals(new byte[]{0,0,0,1,0x65,1,2},f.bytes);
    }
    @Test public void fragmentedLossDropsFrame()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,96);
        a.accept(packet(1,10,false,(byte)0x7c,(byte)0x85,(byte)1));
        assertNull(a.accept(packet(3,10,true,(byte)0x7c,(byte)0x45,(byte)2)));
    }
    @Test public void digestUsesFullRtspUri()throws Exception{
        String x=H264Compat.digest("Digest realm=\"cam\", nonce=\"nonce\"","u","p","DESCRIBE","rtsps://192.168.1.19:554/live",1);
        assertTrue(x.contains("uri=\"rtsps://192.168.1.19:554/live\""));
        assertFalse(x.contains("password="));
    }
}
