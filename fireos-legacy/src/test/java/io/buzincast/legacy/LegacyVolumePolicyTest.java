package io.buzincast.legacy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class LegacyVolumePolicyTest {
    private static final class Output implements LegacyVolumePolicy.Output {
        int index=8,writes;
        float gain;
        boolean fixed,available=true;
        final List<Integer> steps=new ArrayList<>();
        public int index() {return index;}
        public int maximum() {return 10;}
        public void index(int value) {writes++;if(!fixed)index=value;}
        public void gain(float value) {gain=value;}
        public boolean step(int direction) {if(!available)return false;steps.add(direction);return true;}
    }
    @Test public void senderUsesSystemStreamWithoutDoubleAttenuationOrEcho() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-12,0);
        assertEquals(6,audio.index);assertEquals(1,audio.gain,0);assertEquals(-12,policy.query(),.0001);
        policy.poll(200);assertTrue(audio.steps.isEmpty());assertEquals(1,audio.writes);
        policy.sender(Float.NaN,300);policy.sender(Float.POSITIVE_INFINITY,301);
        assertEquals(6,audio.index);assertEquals(1,audio.writes);
        policy.connected(false);assertEquals(6,audio.index);assertEquals(-1,audio.gain,0);
    }
    @Test public void unsyncedSenderUsesSoftwareGainAndNormalizesMute() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.configure(false);policy.connected(true);policy.sender(-12,0);
        assertEquals(8,audio.index);assertEquals(Math.pow(10,-12.0/20),audio.gain,.0001);
        assertEquals(-12,policy.query(),.0001);
        audio.index=3;policy.poll(200);assertTrue(audio.steps.isEmpty());assertEquals(-12,policy.query(),.0001);
        policy.sender(-30,300);assertEquals(0,audio.gain,0);assertEquals(-144,policy.query(),0);
        assertEquals(0,audio.writes);policy.configure(true);assertEquals(0,audio.index);assertEquals(1,audio.gain,0);
        policy.connected(false);assertEquals(3,audio.index);
    }
    @Test public void driveReceiverVolumeOneDacpStepAtATime() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-18,0);audio.index=7;policy.poll(200);
        assertEquals(Arrays.asList(1),audio.steps);assertEquals(-9,policy.query(),.0001);
        policy.poll(400);assertEquals(1,audio.steps.size());
        policy.sender(-15,450);assertEquals(Arrays.asList(1,1),audio.steps);
        policy.sender(-9,500);policy.poll(700);assertEquals(2,audio.steps.size());
        assertEquals(7,audio.index);assertEquals(1,audio.writes);
    }
    @Test public void reverseOvershootAndTimeoutDoNotIssueExtraCommands() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-12,0);audio.index=4;policy.poll(100);
        assertEquals(Arrays.asList(-1),audio.steps);
        policy.sender(-24,200);assertEquals(1,audio.steps.size());assertEquals(4,audio.index);
        audio.index=5;policy.poll(300);assertEquals(Arrays.asList(-1,1),audio.steps);
        policy.poll(1200);policy.sender(-6,1300);assertEquals(8,audio.index);
        assertEquals(2,audio.steps.size());
    }
    @Test public void commandLimitAndUnavailableSenderAreBounded() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-21,0);audio.index=9;policy.poll(100);
        for(int i=0;i<40;i++)policy.sender(-21,101+i);
        assertEquals(32,audio.steps.size());
        audio.available=false;audio.index=6;policy.poll(300);
        assertEquals(32,audio.steps.size());policy.sender(-6,400);assertEquals(8,audio.index);
    }
    @Test public void onlyRestoresVolumeParkedAtMuteAndNeverTouchesUnownedStream() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.sender(-144,0);assertEquals(8,audio.index);
        policy.connected(true);policy.sender(-144,0);policy.sender(-30,1);assertEquals(0,audio.index);
        policy.connected(false);assertEquals(8,audio.index);
        policy.connected(true);policy.sender(-144,0);audio.index=4;policy.connected(false);
        assertEquals(4,audio.index);
    }
    @Test public void fixedVolumeRouteUsesSoftwareGain() {
        Output audio=new Output();audio.fixed=true;
        LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-144,0);assertEquals(8,audio.index);assertEquals(0,audio.gain,0);
        policy.sender(0,1);assertEquals(1,audio.gain,0);policy.connected(false);assertEquals(8,audio.index);
    }
    @Test public void independentSliderWaitsForFeedbackAndAppliesEveryIntermediateGain() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.configure(false);policy.connected(true);policy.sender(-12,0);
        policy.setClient(.25f,10);policy.setClient(.2f,11);
        assertEquals(Arrays.asList(-1),audio.steps);assertEquals(.6f,policy.client(),.0001);
        policy.sender(-15,20);
        assertEquals(Arrays.asList(-1,-1),audio.steps);
        assertEquals(.5f,policy.client(),.0001);assertEquals(.8f,policy.receiver(),.0001);
        assertEquals(LegacyVolumePolicy.gain(.5f),audio.gain,.0001);
        assertEquals(-15,policy.query(),.0001);
        policy.sender(-24,30);assertEquals(2,audio.steps.size());
        assertEquals(.2f,policy.client(),.0001);
        assertEquals(8,audio.index);assertEquals(0,audio.writes);
    }
    @Test public void finalTouchPositionOwnsFeedbackAndIndependentTvChangesCannotRepeatTheStep() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.configure(false);policy.connected(true);policy.sender(-12,0);
        policy.stepClient(-1,1);policy.sender(-13.875f,2);
        policy.stepClient(1,3);policy.sender(-12,4);
        policy.setClient(.4f,85);policy.setClient(.5f,90);
        policy.sender(-15,100);
        audio.index--;policy.poll(150);audio.index++;policy.poll(200);
        assertEquals(Arrays.asList(-1,1,-1),audio.steps);
        assertEquals(-15,policy.query(),.0001);assertEquals(0,audio.writes);
    }
    @Test public void approachToMidpointDoesNotDuplicateThePendingDacpRequest() {
        for(float approach:new float[]{.48f,.50f,.52f}) {
            Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
            policy.configure(false);policy.connected(true);policy.sender(-12,0);
            policy.setClient(approach,80);
            policy.setClient(.50f,140);
            assertEquals(Arrays.asList(-1),audio.steps);
            assertEquals(.60f,policy.client(),.0001);
            policy.sender(-15,160);
            assertEquals(.50f,policy.client(),.0001);
            assertEquals(Arrays.asList(-1),audio.steps);
            assertEquals(0,audio.writes);
        }
    }
    @Test public void offCenterDragNeedsAnotherStepAfterMidpointConfirmation() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.configure(false);policy.connected(true);policy.sender(-12,0);
        policy.setClient(.4f,1);policy.sender(-15,2);
        assertEquals(Arrays.asList(-1,-1),audio.steps);
        policy.sender(-18,3);
        assertEquals(2,audio.steps.size());assertEquals(-18,policy.query(),.0001);
    }
    @Test public void clientRemoteUsesSixteenthsWithoutOvershootingOrWritingSystemVolume() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.configure(false);policy.connected(true);policy.sender(-15,0);
        policy.stepClient(1,1);policy.sender(LegacyVolumePolicy.db(.5625f),2);
        policy.stepClient(-1,3);policy.sender(-15,4);
        assertEquals(Arrays.asList(1,-1),audio.steps);
        policy.sender(0,5);policy.stepClient(1,6);
        policy.sender(-144,7);policy.stepClient(-1,8);
        assertEquals(2,audio.steps.size());assertEquals(0,audio.writes);
    }
    @Test public void synchronizedSliderDistinguishesRequestedIndexAndConfirmedSender() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-15,0);policy.setClient(.8f,1);
        assertEquals(8,audio.index);assertEquals(.5f,policy.client(),.0001);
        assertEquals(-6,policy.query(),.0001);assertEquals(Arrays.asList(1),audio.steps);
        policy.sender(-6,2);assertEquals(.8f,policy.client(),.0001);
        policy.poll(100);assertEquals(1,audio.steps.size());
    }
    @Test public void replacingLiveSenderRetiresPendingStepsAndIndependentGain() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.configure(false);policy.connected(true);policy.sender(-24,0);
        policy.setClient(.9f,1);policy.senderChanged();
        assertEquals(1,policy.client(),0);assertEquals(1,audio.gain,0);
        assertEquals(0,policy.query(),0);assertEquals(0,audio.writes);
        policy.sender(-15,2);
        assertEquals(Arrays.asList(1),audio.steps);
        assertEquals(.5f,policy.client(),.0001);
        assertEquals(LegacyVolumePolicy.gain(.5f),audio.gain,.0001);
    }
    @Test public void replacingMutedSenderPreservesRestorationAtFinalDisconnect() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.connected(true);policy.sender(-144,0);policy.senderChanged();
        assertEquals(0,audio.index);assertEquals(-144,policy.query(),0);
        assertEquals(1,audio.writes);assertTrue(audio.steps.isEmpty());
        policy.connected(false);
        assertEquals(8,audio.index);assertEquals(2,audio.writes);
    }
    @Test public void invalidOrDetachedSliderAndRetiredFeedbackCannotSendCommands() {
        Output audio=new Output();LegacyVolumePolicy policy=new LegacyVolumePolicy(audio);
        policy.setClient(.2f,0);policy.connected(true);
        policy.setClient(Float.NaN,1);policy.setClient(Float.POSITIVE_INFINITY,2);
        policy.stepClient(0,3);policy.stepClient(2,4);
        assertTrue(audio.steps.isEmpty());assertEquals(0,audio.writes);
        policy.configure(false);policy.setClient(.2f,5);policy.endDrive();
        policy.sender(-15,6);policy.connected(false);policy.stepClient(1,7);
        assertEquals(Arrays.asList(-1),audio.steps);
    }
}
