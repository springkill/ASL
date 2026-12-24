package io.github.mekhontsev.magicdesk;

import android.content.Context;
import io.github.mekhontsev.magicdesk.documents.PhoneStorage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

/** Each executor owns its launch files; their identity follows the store, not its display name. */
final class GuestLaunchSettings implements PhoneStorage.Settings {
    static final String DIR=".magicdesk-launch";
    final CommandExecution execution;
    private final String directory,base,store;
    // Shell has one HOME across Android profiles. Consent belongs to the client package.
    private final String storageSuffix=".storage."+android.os.Process.myUid();
    static String scope(Context context,GuestEnvironmentCatalog.Entry entry) {
        return scope(new CommandExecution(context,entry.backend()),entry.store());
    }
    static String scope(CommandExecution execution,String store) { return scope(execution.scope,store); }
    static String scope(String executor,String store) { return executor+":"+store; }
    GuestLaunchSettings(Context context,String scope) throws IOException {
        this(executor(context,scope),scope.split(":",3)[2]);
        if (!execution.scope.equals(scope.substring(0,scope.length()-store.length()-1)))
            throw new IOException("Linux executor identity changed");
    }
    /** Settings of an instance store reached through an executor that is already selected. */
    GuestLaunchSettings(CommandExecution execution,String store) throws IOException {
        Path path=Path.of(store);
        if (!path.isAbsolute() || !path.normalize().toString().equals(store) || path.getFileName()==null
                || !UUID.fromString(path.getFileName().toString()).toString().equals(path.getFileName().toString()))
            throw new IOException("Invalid Linux instance store");
        this.execution=execution;
        this.store=store;
        directory=ShellCommandLine.quote(execution.home+"/"+DIR+path.getParent());
        base=directory+"/"+path.getFileName();
    }
    private static CommandExecution executor(Context context,String scope) throws IOException {
        String[] parts=scope.split(":",3);
        if (parts.length!=3) throw new IOException("Invalid Linux instance");
        return new CommandExecution(context,switch(parts[0]) {
            case "app" -> DesktopExecBackend.APP; case "shell" -> DesktopExecBackend.SHELL;
            default -> throw new IOException("Unsupported Linux executor");
        });
    }
    private static String run(ShellCommandSession session,String command) throws IOException {
        var r=session.execute(command);
        if (r.exitCode()!=0) throw new IOException("Cannot access Linux launch settings: "+r.output());
        return r.output();
    }
    void write(ShellCommandSession session,String suffix,String data) throws IOException {
        if (data==null) run(session,"rm -f -- "+base+suffix);
        else run(session,"(umask 077; mkdir -p -- "+directory+" && t=$(mktemp "+directory+
                "/.new.XXXXXXXX) || exit 1; trap 'rm -f -- \"$t\"' EXIT; printf '%s' "+
                ShellCommandLine.quote(data)+" > \"$t\" && mv -f -- \"$t\" "+base+suffix+")");
    }
    @Override public boolean needsAppGrant() { return execution.backend == DesktopExecBackend.APP; }

    private static final String READ_STORAGE = """
            md_access=OFF
            if [ -f "$md_storage_file" ]; then
                md_extra=
                { IFS= read -r md_access && ! IFS= read -r md_extra && [ -z "$md_extra" ]; } < "$md_storage_file" ||
                    { echo 'Incomplete phone storage setting' >&2; exit 1; }
                case "$md_access" in
                    READ_ONLY|READ_WRITE) ;;
                    *) echo 'Invalid phone storage setting' >&2; exit 1 ;;
                esac
            fi
            """;

    @Override public PhoneStorage phoneStorage() throws IOException {
        try (var session=execution.session("",false)) {
            String mode=run(session,"(md_storage_file="+base+storageSuffix+"\n"+READ_STORAGE+"echo \"$md_access\")");
            return PhoneStorage.valueOf(mode.strip());
        }
    }

    @Override public void phoneStorage(PhoneStorage mode) throws IOException {
        try (var session=execution.session("",false)) {
            write(session,storageSuffix,mode==PhoneStorage.OFF ? null : mode.name()+"\n");
        }
    }

    private static String storageArguments() {
        return """
                md_storage_file="$md_launch_file.storage.${MAGICDESK_COMMAND_UID:?Open a new MagicDesk console}"
                """+READ_STORAGE+"""
                case "$md_access" in
                    READ_ONLY) set -- --magicdesk-phone-storage %s %s "$@" ;;
                    READ_WRITE) set -- --magicdesk-phone-storage %s %s "$@" ;;
                esac
                """.formatted(PhoneStorage.READ_ONLY.option, PhoneStorage.TARGET,
                        PhoneStorage.READ_WRITE.option, PhoneStorage.TARGET);
    }

    GuestNetworkProfile network() throws IOException {
        try (var session=execution.session("",false)) {
            String value=run(session,"if [ -f "+base+".network ]; then cat -- "+base+".network; else printf 'host\\nend\\n'; fi");
            return GuestNetworkProfile.fromSettings(value);
        }
    }
    void network(GuestNetworkProfile profile) throws IOException {
        try (var session=execution.session("",false)) {
            write(session,".network",profile.equals(GuestNetworkProfile.HOST) ? null : profile.settings());
        }
    }
    /** The account Linux launches use unless they name one; empty for the image's own default. */
    String user() throws IOException {
        try (var session=execution.session("",false)) {
            return run(session,"if [ -f "+base+".user ]; then cat -- "+base+".user; fi").trim();
        }
    }
    void user(String user) throws IOException {
        if (!validUser(user)) throw new IOException("Invalid Linux user name");
        try (var session=execution.session("",false)) {
            if (!user.isEmpty() && session.execute(GuestLaunchPlan.TOOL+" exec "+ShellCommandLine.quote(store)+" --user "
                    +ShellCommandLine.quote(user)+" -- /bin/sh -c :").exitCode()!=0)
                throw new MissingUser(user);
            write(session,".user",user.isEmpty() ? null : user+"\n");
        }
    }
    /** The named account cannot run commands in this environment. */
    static final class MissingUser extends IOException {
        final String user;
        MissingUser(String user) { super("Linux account "+user+" does not exist in this environment"); this.user=user; }
    }
    static boolean validUser(String user) {
        return user != null && (user.isEmpty() || user.matches("[a-z_][a-z0-9_-]{0,30}"));
    }
    static String arguments() {
        return "md_launch_root=\"$HOME/"+DIR+"\"\n"+"""
                if [ -d "$md_launch_root" ]; then
                    case "$md_store" in */*|.|..) ;; *)
                        md_store=$(md_parent=; md_cli path "$md_store") || exit $?
                        md_selected= ;;
                    esac
                    md_launch_store=${md_store%/}
                    case "$md_launch_store/" in /*/../*|*/./*|*//*|[!/]*) md_launch_store=$(realpath -- "$md_store") || exit 1;; esac
                    md_launch_file="$md_launch_root$md_launch_store"
                """+GuestFolderPublication.folderArguments()+storageArguments()+"""
                    if [ -f "$md_launch_file.network" ]; then
                        md_end=
                        {
                            IFS= read -r md_mode || exit 1
                            case "$md_mode" in none|bridge) ;; *) echo 'Invalid Linux network mode' >&2; exit 1;; esac
                            set -- --magicdesk-default-network "$md_mode" "$@"
                            while IFS= read -r md_rule; do
                                case "$md_rule" in end) md_end=1; break;; esac
                                set -- --magicdesk-default-publish "$md_rule" "$@"
                            done
                        } < "$md_launch_file.network"
                        [ "$md_end" = 1 ] || { echo 'Incomplete Linux network settings' >&2; exit 1; }
                    fi
                    if [ -f "$md_launch_file.user" ]; then
                        md_user=; IFS= read -r md_user < "$md_launch_file.user" || [ -n "$md_user" ] || exit 1
                        case "$md_user" in ''|[!a-z_]*|*[!a-z0-9_-]*) echo 'Invalid Linux default user' >&2; exit 1;; esac
                        set -- --magicdesk-default-user "$md_user" "$@"
                    fi
                fi
                """;
    }
}
