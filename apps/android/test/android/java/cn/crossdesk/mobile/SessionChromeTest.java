package cn.crossdesk.mobile;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Formatting and footprint rules for the stats readout and the virtual mouse. */
public class SessionChromeTest {
    private static final int DURATION = 0, MODE = 1, FPS = 2, BITRATE = 3, RTT = 4, FRAME = 5,
            LOSS = 6, RESOLUTION = 7, NETWORK = 8, QUALITY = 9;
    private static final int FULL = 0, COMPACT = 1, TIGHT = 2, MINIMAL = 3;

    @Test public void clockStartsAtConnectAndKeepsSixDigits(){
        assertEquals("—",SessionStatsHud.clock(-1));
        assertEquals("00:00:00",SessionStatsHud.clock(0));
        assertEquals("00:01:05",SessionStatsHud.clock(65000));
        assertEquals("01:02:05",SessionStatsHud.clock(3_725_000));
        assertEquals("23:59:59",SessionStatsHud.clock(86_399_000));
        assertEquals(8,SessionStatsHud.clock(600_000_000).length());
    }

    @Test public void standardFramesKeepTheirNameAndOtherSizesKeepPixels(){
        assertEquals("1080P",SessionStatsHud.resolution(1920,1080));
        assertEquals("1080P",SessionStatsHud.resolution(1080,1920));
        assertEquals("1440P",SessionStatsHud.resolution(2560,1440));
        assertEquals("4K",SessionStatsHud.resolution(3840,2160));
        assertEquals("720P",SessionStatsHud.resolution(1280,720));
        String odd=SessionStatsHud.resolution(1600,900);
        assertTrue(odd.contains("1600"));
        assertTrue(odd.contains("900"));
        assertFalse("1080P".equals(odd));
        assertEquals("—",SessionStatsHud.resolution(0,1080));
    }

    @Test public void tiersDropOptionalRowsBeforeTheCore(){
        for(int index=0;index<=QUALITY;index++)assertTrue(SessionStatsHud.shown(FULL,index,1,"Wi-Fi"));
        assertFalse(SessionStatsHud.shown(FULL,QUALITY,-1,"Wi-Fi"));
        assertFalse(SessionStatsHud.shown(FULL,NETWORK,1,""));
        assertTrue(SessionStatsHud.shown(COMPACT,NETWORK,1,"Wi-Fi"));
        assertFalse(SessionStatsHud.shown(COMPACT,QUALITY,1,"Wi-Fi"));
        for(int index=0;index<=QUALITY;index++){
            boolean core=index==DURATION||index==FPS||index==BITRATE||index==RTT||index==LOSS||index==RESOLUTION;
            assertEquals(core,SessionStatsHud.shown(TIGHT,index,1,"Wi-Fi"));
        }
        for(int index=0;index<=QUALITY;index++){
            boolean minimal=index==FPS||index==BITRATE||index==LOSS;
            assertEquals(minimal,SessionStatsHud.shown(MINIMAL,index,1,"Wi-Fi"));
        }
    }

    @Test public void mouseFootprintKeepsTheApprovedSketchRatio(){
        // 120 x 132: five wide for every five and a half tall, the sketch's upright mouse.
        assertEquals(VirtualMouseBar.WIDTH_DP*11,VirtualMouseBar.HEIGHT_DP*10);
        assertEquals(VirtualMouseBar.HEIGHT_DP,VirtualMouseBar.KEYS_DP+VirtualMouseBar.DRAG_DP);
        assertTrue(VirtualMouseBar.KEYS_DP>=80);
        assertTrue(VirtualMouseBar.DRAG_DP>=44);
        assertTrue(VirtualMouseBar.WHEEL_WIDTH_DP<VirtualMouseBar.WIDTH_DP/2);
        assertTrue(VirtualMouseBar.WHEEL_HEIGHT_DP>=36&&VirtualMouseBar.WHEEL_HEIGHT_DP<=40);
        assertTrue(VirtualMouseBar.WHEEL_HEIGHT_DP<=VirtualMouseBar.KEYS_DP);
        // Each key still offers roughly 48dp of reach once the wheel takes the seam.
        assertTrue(VirtualMouseBar.WIDTH_DP/2-VirtualMouseBar.WHEEL_WIDTH_DP/2>=48);
        assertTrue(VirtualMouseBar.COLLAPSED_DP>=48);
        assertTrue(VirtualMouseBar.BADGE_DP<VirtualMouseBar.COLLAPSED_DP);
    }

    @Test public void keysGiveWayToTheCornerThePointerReached(){
        int width=VirtualMouseBar.WIDTH_DP,height=VirtualMouseBar.HEIGHT_DP,view=1080;
        float gap=6,liftPx=24,maxX=view-width-8,maxY=800;
        // A tip at the far right keeps its place; the keys move to its left.
        float[] right=RemoteVideoView.mouseBarPlacement(view-1,400,width,height,liftPx,gap,view,maxX,maxY);
        assertTrue(right[0]+width<=view-1-gap+0.01f);
        assertEquals(400+liftPx,right[1],0.01f);
        // A tip at the top-right corner cannot dock below or to the right.
        float[] corner=RemoteVideoView.mouseBarPlacement(view-1,0,width,height,liftPx,gap,view,maxX,0);
        assertTrue(corner[0]>=0);
        assertTrue(corner[0]+width<=view-1);
        assertEquals(0,corner[1],0.01f);
        // Away from the edges the keys still hang below-right of the tip.
        float[] middle=RemoteVideoView.mouseBarPlacement(400,400,width,height,liftPx,gap,view,maxX,maxY);
        assertEquals(400+gap,middle[0],0.01f);
        assertEquals(400+liftPx,middle[1],0.01f);
    }
}