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
    @Test public void cameraH265WithoutFmtp()throws Exception{
        H264Compat.Video v=H264Compat.selectVideo("v=0\r\na=control:*\r\nm=audio 0 RTP/AVP 8\r\na=rtpmap:8 PCMA/8000/1\r\na=control:audio\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H265/90000\r\na=control:video\r\n");
        assertTrue(v.hevc);assertEquals(96,v.payload);assertNull(v.vps);assertNull(v.sps);assertNull(v.pps);
        assertEquals("video",v.control);
    }
    @Test public void hevcInBandParametersAndIdr()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,null,96,true);
        assertNull(a.accept(packet(1,10,false,(byte)0x40,(byte)1,(byte)0x11)));
        assertNull(a.accept(packet(2,10,false,(byte)0x42,(byte)1,(byte)0x22)));
        assertNull(a.accept(packet(3,10,false,(byte)0x44,(byte)1,(byte)0x33)));
        H264Compat.Frame f=a.accept(packet(4,10,true,(byte)0x26,(byte)1,(byte)0x55));
        assertTrue(a.ready());assertNotNull(f);assertTrue(f.key);
        assertArrayEquals(new byte[]{0x40,1,0x11},a.vps);
        assertArrayEquals(new byte[]{0x42,1,0x22},a.sps);
        assertArrayEquals(new byte[]{0x44,1,0x33},a.pps);
    }
    @Test public void hevcAggregationPacket()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,null,96,true);
        assertNull(a.accept(packet(1,10,false,(byte)0x60,(byte)1,
            (byte)0,(byte)3,(byte)0x40,(byte)1,(byte)2,
            (byte)0,(byte)3,(byte)0x42,(byte)1,(byte)3,
            (byte)0,(byte)3,(byte)0x44,(byte)1,(byte)4)));
        assertTrue(a.ready());
        H264Compat.Frame f=a.accept(packet(2,10,true,(byte)0x26,(byte)1,(byte)5));
        assertNotNull(f);assertTrue(f.key);
    }
    @Test public void hevcFragmentationPreservesTwoByteHeader()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,null,96,true);
        assertNull(a.accept(packet(65535,10,false,(byte)0x62,(byte)1,(byte)0x93,(byte)5)));
        H264Compat.Frame f=a.accept(packet(0,10,true,(byte)0x62,(byte)1,(byte)0x53,(byte)6));
        assertNotNull(f);assertTrue(f.key);assertArrayEquals(new byte[]{0,0,0,1,0x26,1,5,6},f.bytes);
    }
    @Test public void hevcFragmentGapDropsFrame()throws Exception{
        H264Compat.Assembler a=new H264Compat.Assembler(null,null,null,96,true);
        a.accept(packet(1,10,false,(byte)0x62,(byte)1,(byte)0x93,(byte)5));
        assertNull(a.accept(packet(3,10,true,(byte)0x62,(byte)1,(byte)0x53,(byte)6)));
    }
    @Test(expected=IOException.class) public void unsupportedDonlRejected()throws Exception{
        H264Compat.selectVideo("m=video 0 RTP/AVP 96\r\na=rtpmap:96 H265/90000\r\na=fmtp:96 sprop-max-don-diff=1\r\na=control:video\r\n");
    }
    @Test public void digestUsesFullRtspUri()throws Exception{
        String x=H264Compat.digest("Digest realm=\"cam\", nonce=\"nonce\"","u","p","DESCRIBE","rtsps://192.168.1.19:554/live",1);
        assertTrue(x.contains("uri=\"rtsps://192.168.1.19:554/live\""));
        assertFalse(x.contains("password="));
    }
}
