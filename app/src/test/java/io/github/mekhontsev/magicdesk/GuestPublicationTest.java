package io.github.mekhontsev.magicdesk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class GuestPublicationTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    @Test public void perStoreArgumentRecordsAreDataAndIncompleteTablesFailClosed() throws Exception {
        Path home=temp.getRoot().toPath(),store=Files.createDirectories(home.resolve("a space/instances/id"));
        Path table=home.resolve(GuestLaunchSettings.DIR+store+".bindings");
        String shell=Files.isExecutable(Path.of("/system/bin/sh")) ? "/system/bin/sh" : "/bin/sh";
        var cmd=new ProcessBuilder(shell,"-c","md_store=$1; shift; "+GuestLaunchSettings.arguments()+
                "printf '%s\\n' \"$@\"", "test", store.toString(),"--","/bin/test").redirectErrorStream(true);
        cmd.environment().put("HOME",home.toString());
        assertEquals(List.of("--","/bin/test"),output(cmd,0));
        Files.createDirectories(table.getParent());
        String path="/mnt/android/quote ' $(false); spaces";
        Files.writeString(table,"--bind-fuse-ro\n@peer\n"+path+"\nend\n");
        assertEquals(List.of("--bind-fuse-ro","@peer",path,"--","/bin/test"),output(cmd,0));
        Files.writeString(table,"--bind-fuse-ro\n@peer\n");
        assertEquals(List.of("Android providers are unavailable"),output(cmd,1));
        Files.writeString(table,"--bind-fuse-ro\n@peer\n"+path+"\n--usb-provider\nusb-peer\nend\n");
        assertEquals(List.of("--usb-provider","usb-peer","--bind-fuse-ro","@peer",path,"--","/bin/test"),output(cmd,0));
        Files.writeString(table,"--usb-provider\nusb-peer\nend\n");
        assertEquals(List.of("--usb-provider","usb-peer","--","/bin/test"),output(cmd,0));
        for (String invalid:List.of("","--usb-provider\n","--usb-provider\n\nend\n","--usb-provider\nend\n",
                "--usb-provider\npeer\n--network\nbridge\nend\n")) {
            Files.writeString(table,invalid);
            assertEquals(List.of("Android providers are unavailable"),output(cmd,1));
        }
        Files.delete(table);
        Path network=home.resolve(GuestLaunchSettings.DIR+store+".network");
        Files.writeString(network,"bridge\n127.0.0.1:8000:80/tcp\nend\n");
        assertEquals(List.of("--magicdesk-default-publish","127.0.0.1:8000:80/tcp","--magicdesk-default-network","bridge","--","/bin/test"),output(cmd,0));
        Files.writeString(network,"none\n");
        assertEquals(List.of("Incomplete Linux network settings"),output(cmd,1));
        Files.delete(network);
        Path user=home.resolve(GuestLaunchSettings.DIR+store+".user");
        Files.writeString(user,"alex\n");
        assertEquals(List.of("--magicdesk-default-user","alex","--","/bin/test"),output(cmd,0));
        for (String invalid : List.of("\n","-x\n","Alex\n","a b\n","$(false)\n")) {
            Files.writeString(user,invalid);
            assertEquals(invalid,List.of("Invalid Linux default user"),output(cmd,1));
        }
        assertTrue(GuestLaunchSettings.validUser("") && GuestLaunchSettings.validUser("alex"));
        assertFalse(GuestLaunchSettings.validUser("-x") || GuestLaunchSettings.validUser("a b") || GuestLaunchSettings.validUser(null));
    }
    private static List<String> output(ProcessBuilder cmd,int code) throws Exception {
        return FixtureCommand.output(cmd, code, 5000).lines().toList();
    }
}
