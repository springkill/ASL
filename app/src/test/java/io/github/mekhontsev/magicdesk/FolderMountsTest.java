package io.github.mekhontsev.magicdesk;

import org.junit.Test;

public final class FolderMountsTest {
    @Test public void onlyTheEnvironmentsOwnHomeIsRefused() throws Exception {
        RuntimeSourceFixture.verify("""
                static final String INDEPENDENT = "local", STORE = "/data/linux/instances/";
                record Uri(String scheme, String authority, String document) {
                    String getScheme() { return scheme; }
                    String getAuthority() { return authority; }
                }
                static class DocumentsContract {
                    static boolean isTreeUri(Uri uri) { return uri.document() != null; }
                    static String getTreeDocumentId(Uri uri) { return uri.document(); }
                }
                static class App {
                    String getPackageName() { return "asl"; }
                    String getString(int id) { return "own home"; }
                }
                static class R { static class string { static final int folder_own_home = 1; } }
                static class LinuxHomeProvider {
                    static final String SUFFIX = ".linux-documents";
                    static final Map<String, String> HOMES = Map.of(
                            "app:a", "app:10100:" + STORE + "one", "app:b", "app:10100:" + STORE + "two",
                            "shell:c", "shell:2000:" + STORE + "one", "capsule:home", "local");
                    static boolean owns(App app, String scope, String document) throws IOException {
                        String home = HOMES.get(document.substring(0, document.indexOf(':', document.indexOf(':') + 1)));
                        if (home == null) throw new IOException("unavailable");
                        return home.equals(scope);
                    }
                }
                final App app = new App();
                """ + RuntimeSourceFixture.methods("documents/FolderMounts", "checkTree") + """
                static String refusal(String scope, Uri tree) {
                    try { new Fixture().checkTree(scope, tree); return ""; }
                    catch (IOException refused) { return refused.getMessage(); }
                }
                static Uri home(String document) { return new Uri("content", "asl.linux-documents", document); }
                public static void verify() {
                    String one = "app:10100:" + STORE + "one";
                    check(refusal(one, home("app:a:~")).equals("own home"), "own home");
                    check(refusal(one, home("app:a:~/Projects")).equals("own home"), "folder in its own home");
                    check(refusal(one, home("app:b:~/Projects")).isEmpty(), "another environment");
                    check(refusal(one, home("shell:c:~")).isEmpty(), "same path under another executor");
                    check(refusal("shell:2000:" + STORE + "one", home("shell:c:/")).equals("own home"), "own Shell home");
                    check(refusal("local", home("capsule:home:~/Projects")).equals("own home"), "own Capsule home");
                    check(refusal("local", new Uri("content", "other.linux-documents", "capsule:home:~")).isEmpty(),
                            "another Capsule");
                    check(refusal(one, home("app:gone:~")).equals("unavailable"), "unknown home");
                    check(refusal(one, new Uri("content", "files", "primary:Projects")).isEmpty(), "phone folder");
                    check(refusal(one, new Uri("file", "files", "a")).equals("Invalid folder"), "scheme");
                }
                """);
    }
}
