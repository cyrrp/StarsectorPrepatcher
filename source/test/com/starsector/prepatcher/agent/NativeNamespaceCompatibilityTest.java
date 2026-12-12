package com.starsector.prepatcher.agent;

import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.lang.instrument.ClassFileTransformer;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import org.objectweb.asm.util.*;
import java.io.*;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import com.starsector.prepatcher.agent.uieconomy.IndustryMarketMutationTransformer;
import com.starsector.prepatcher.agent.uieconomy.TradeMarketMutationTransformer;
import com.starsector.prepatcher.agent.uieconomy.MarketOverviewMutationTransformer;
import com.starsector.prepatcher.agent.aotd.AoTDEconomyRestoreCompletionTransformer;
import com.starsector.prepatcher.agent.uieconomy.VanillaMarketOpenLocalizationContractTransformer;

/** Native Linux bytes, the production ordered pipeline, and native output: no renamed game installation. */
public final class NativeNamespaceCompatibilityTest {
    private static void require(boolean ok,String text) { if(!ok) throw new AssertionError(text); }
    private static String text(byte[] bytes) {
        StringWriter out=new StringWriter();
        new ClassReader(bytes).accept(new TraceClassVisitor(new PrintWriter(out)),0);
        return out.toString();
    }
    public static void main(String[] args) throws Exception {
        GameNamespace ns=GameNamespace.current();
        require(System.getProperty("starsector.prepatcher.gameNamespace") != null,"native namespace was not detected");
        PrepatcherConfig config=PrepatcherConfig.load(Path.of(args[0]));
        ClassLoader loader=ClassLoader.getSystemClassLoader();
        var transformPlan = new PrepatcherTransformer(config, loader);
        require(transformPlan.starfieldTarget != null, "missing native starfield target");
        Set<String> targets=new TreeSet<>(transformPlan.targetClasses);
        targets.addAll(FastForwardPresentationTransformer.TARGET_CLASSES);
        targets.addAll(ReadOnlyUiEconomyStepTransformer.TARGET_CLASSES);
        targets.addAll(IndustryMarketMutationTransformer.TARGET_CLASSES);
        targets.addAll(VanillaMarketOpenLocalizationContractTransformer.TARGET_CLASSES);
        targets.add(TradeMarketMutationTransformer.TARGET);
        targets.add(MarketOverviewMutationTransformer.TARGET);
        targets.add(AoTDEconomyRestoreCompletionTransformer.TARGET);
        targets.remove(ReadOnlyUiEconomyStepTransformer.NEX_MARKET_CMD);
        Map<String,byte[]> input=new TreeMap<>();
        for(int i=1;i<args.length;i++) try(JarFile jar=new JarFile(args[i])) {
            for(JarEntry e:Collections.list(jar.entries())) if(e.getName().endsWith(".class")) {
                String n=e.getName().substring(0,e.getName().length()-6);
                if(targets.contains(ns.canonicalName(n))) input.put(n,jar.getInputStream(e).readAllBytes());
            }
        }
        Set<String> found=new HashSet<>(); input.keySet().forEach(n -> found.add(ns.canonicalName(n)));
        Files.write(Path.of(args[0]).toAbsolutePath().getParent().resolve("native-targets.txt"),
                input.keySet().stream().map(n -> n.replace('/','.')).toList());
        Set<String> missing=new TreeSet<>(targets); missing.removeAll(found);
        require(missing.isEmpty(),"unmapped/missing optimizer targets "+missing);
        int patched=0;
        OrderedTransformerPipeline pipeline=PrepatcherAgent.createOrderedPipeline(config,transformPlan,loader,Path.of(args[0]).toAbsolutePath().getParent(),false,true,true,true,true,true);
        for(var e:input.entrySet()) {
            String name=e.getKey(); byte[] original=e.getValue();
            require(text(original).equals(text(ns.toNative(ns.toCanonical(original)))),"namespace roundtrip differs: "+name);
            byte[] earlierRepaired=IllegalObfuscatedMemberNameRepair.repair(name,original);
            require(text(earlierRepaired).equals(text(ns.toNativeRuntime(ns.toCanonical(earlierRepaired),false,earlierRepaired))),
                    "namespace transport lost earlier-agent member spelling: "+name);
            byte[] result=pipeline.transform(loader,name,null,null,original);
            if (result != null) OptionalModLinkageAudit.verify(original, result);
            require(System.getProperty("starsector.prepatcher.pipelineFailure."+name.replace('/','.'))==null,"production pipeline rejected "+name);
            if(result==null) continue;
            require(new ClassReader(result).getClassName().equals(name),"native class identity changed "+name);
            ClassNode node=new ClassNode(); new ClassReader(result).accept(node,0);
            for(MethodNode m:node.methods) if((m.access&(Opcodes.ACC_ABSTRACT|Opcodes.ACC_NATIVE))==0)
                new Analyzer<>(new BasicVerifier()).analyze(node.name,m);
            byte[] twice=pipeline.transform(loader,name,null,null,result);
            require(System.getProperty("starsector.prepatcher.pipelineFailure."+name.replace('/','.'))==null,"second pass rejected "+name);
            if (twice!=null && !text(result).equals(text(twice))) {
                Path reports=Path.of(args[0]).toAbsolutePath().getParent();
                Files.writeString(reports.resolve("native-idempotence-before.txt"),text(result));
                Files.writeString(reports.resolve("native-idempotence-after.txt"),text(twice));
                throw new AssertionError("non-idempotent native pipeline "+name);
            }
            patched++;
        }
        String shipName=ns.nativeName("com/fs/starfarer/combat/entities/Ship");
        byte[] repairedShip=IllegalObfuscatedMemberNameRepair.repair(shipName,input.get(shipName));
        byte[] transformedShip=pipeline.transform(loader,shipName,null,null,repairedShip);
        require(transformedShip!=null,"repaired Ship did not exercise the production mutation pipeline");
        require(slotCoverCalls(repairedShip).equals(slotCoverCalls(transformedShip)),
                "Ship.initSlotCovers lost native member linkage after earlier-agent repair");
        byte[] sample=input.get(ns.nativeName("com/fs/starfarer/campaign/CampaignEngine"));
        ClassNode repairFixture=new ClassNode(); new ClassReader(sample).accept(repairFixture,0);
        repairFixture.fields.add(new FieldNode(Opcodes.ACC_PUBLIC,"while.new","I",null,null));
        ClassWriter repairWriter=new ClassWriter(0); repairFixture.accept(repairWriter);
        byte[] repairInput=repairWriter.toByteArray();
        OrderedTransformerPipeline repairOnly=new OrderedTransformerPipeline(List.of(
                new OrderedTransformerPipeline.Stage("no optional patches",new ClassFileTransformer() {})),true);
        byte[] repaired=repairOnly.transform(loader,repairFixture.name,null,null,repairInput);
        require(Arrays.equals(repaired,IllegalObfuscatedMemberNameRepair.repair(repairFixture.name,repairInput)),
                "mandatory repair without optional patches must preserve native bytecode exactly");
        ClassFileTransformer mutate=(new ClassFileTransformer() {
            public byte[] transform(ClassLoader l,String n,Class<?> c,java.security.ProtectionDomain d,byte[] b) {
                ClassNode node=new ClassNode();new ClassReader(b).accept(node,0);
                node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC,"spp$testRollback","I",null,null));
                ClassWriter writer=new ClassWriter(0);node.accept(writer);return writer.toByteArray();
            }
        });
        ClassFileTransformer reject=(new ClassFileTransformer() {
            public byte[] transform(ClassLoader l,String n,Class<?> c,java.security.ProtectionDomain d,byte[] b) {throw new IllegalStateException("intentional namespace rollback test");}
        });
        OrderedTransformerPipeline failing=new OrderedTransformerPipeline(List.of(new OrderedTransformerPipeline.Stage("mutation",mutate),new OrderedTransformerPipeline.Stage("rejection",reject)),false);
        require(failing.transform(loader,new ClassReader(sample).getClassName(),null,null,sample)==null,"rollback must preserve original native bytes");
        System.out.println("OK native namespace targets="+input.size()+" patched="+patched+" roundtrip/native-identity/full-order/ASM/idempotency/atomic-rollback/earlier-member-spelling/slot-cover-linkage");
    }
    private static List<String> slotCoverCalls(byte[] bytes) {
        ClassNode node=new ClassNode();new ClassReader(bytes).accept(node,0);
        List<String> calls=new ArrayList<>();
        for(MethodNode method:node.methods) if(method.name.equals("initSlotCovers"))
            for(AbstractInsnNode insn:method.instructions) if(insn instanceof MethodInsnNode call)
                calls.add(call.owner+'\t'+call.name+'\t'+call.desc);
        require(!calls.isEmpty(),"Ship.initSlotCovers calls were not found");
        return calls;
    }
}
