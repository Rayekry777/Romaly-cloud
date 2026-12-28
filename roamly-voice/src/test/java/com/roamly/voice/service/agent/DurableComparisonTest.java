package com.roamly.voice.service.agent;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.voice.service.agent.DurableComparison.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class DurableComparisonTest {
    @Test void resumesAcrossProcessBoundary(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var snapshot=dir.resolve("price.json");
        var input=new Input(List.of(new Fact(1,5600L,1,2,null,null),new Fact(2,7600L,2,3,null,null)),2);
        var result=DurableComparison.run("price",input,null);
        java.nio.file.Files.writeString(snapshot,result.checkpoint());
        // Windows has a 32K command-line limit for the cloud test classpath.
        var args=dir.resolve("classpath.args");
        String cp=System.getProperty("java.class.path").replace('\\','/');
        java.nio.file.Files.writeString(args,"-cp \"%s\"".formatted(cp));
        var child=new ProcessBuilder(java.nio.file.Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "@"+args,DurableComparisonTest.class.getName(),snapshot.toString())
                .inheritIO().start();
        try {
            assertTrue(child.waitFor(30,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0,child.exitValue());
        } finally { if(child.isAlive()) child.destroyForcibly(); }
    }

    public static void main(String[] args) throws Exception {
        // A fresh calculation would be inconclusive. Only the committed turn contains the price difference.
        var empty=new Input(List.of(new Fact(1,null,null,null,null,null)),0);
        var saved=java.nio.file.Files.readString(java.nio.file.Path.of(args[0]));
        if(!DurableComparison.run("price",empty,saved).summary().contains("20.00"))
            throw new IllegalStateException("Committed comparison was lost");
    }

    @Test void restartUsesCommittedDurableTurnAndNoExternalModel() {
        Input facts=new Input(List.of(new Fact(1,5600L,1,2,900L,"WALK"),new Fact(2,7600L,2,3,390L,"WALK")),2);
        var price=DurableComparison.run("price",facts,null);
        assertTrue(price.summary().contains("20.00"));
        var recovered=DurableComparison.run("price",facts,price.checkpoint());
        assertEquals(price.summary(),recovered.summary());
        assertTrue(DurableComparison.run("travel",facts,null).summary().contains("第 2 项"));
        assertThrows(IllegalArgumentException.class,()->DurableComparison.run("trade",facts,null));
    }
}
