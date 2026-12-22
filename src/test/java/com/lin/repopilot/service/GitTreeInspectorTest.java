package com.lin.repopilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lin.repopilot.common.BizException;
import com.lin.repopilot.common.ErrorCode;
import com.lin.repopilot.model.dto.TreeEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectInserter;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.TreeFormatter;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fixture-based verification: builds a local git repository with a symlink and a submodule (gitlink)
 * using JGit objects, then checks the inspector reports them without following the symlink.
 */
class GitTreeInspectorTest {

    @TempDir
    Path tempDir;

    private static final String SUBMODULE_SHA = "1234567890123456789012345678901234567890";

    @Test
    void listsDirectChildrenAndMarksSymlinkSubmoduleAndSensitiveFiles() throws Exception {
        Path dir = tempDir.resolve("repo");
        ObjectId commitId;
        try (Repository repo = new FileRepositoryBuilder()
                .setGitDir(dir.resolve(".git").toFile())
                .setWorkTree(dir.toFile())
                .build()) {
            repo.create(true);
            try (ObjectInserter inserter = repo.newObjectInserter()) {
                ObjectId readme = inserter.insert(Constants.OBJ_BLOB, "hello".getBytes(StandardCharsets.UTF_8));
                ObjectId env = inserter.insert(Constants.OBJ_BLOB, "SECRET=not-read".getBytes(StandardCharsets.UTF_8));
                ObjectId envExample = inserter.insert(Constants.OBJ_BLOB, "SECRET=".getBytes(StandardCharsets.UTF_8));
                ObjectId link = inserter.insert(Constants.OBJ_BLOB, "/etc/passwd".getBytes(StandardCharsets.UTF_8));
                ObjectId appProps = inserter.insert(Constants.OBJ_BLOB, "a=b".getBytes(StandardCharsets.UTF_8));

                TreeFormatter modulesTree = new TreeFormatter();
                modulesTree.append("sub", FileMode.GITLINK, ObjectId.fromString(SUBMODULE_SHA));
                ObjectId modulesTreeId = inserter.insert(modulesTree);

                TreeFormatter configTree = new TreeFormatter();
                configTree.append("app.properties", FileMode.REGULAR_FILE, appProps);
                ObjectId configTreeId = inserter.insert(configTree);

                TreeFormatter rootTree = new TreeFormatter();
                rootTree.append("README.md", FileMode.REGULAR_FILE, readme);
                rootTree.append(".env", FileMode.REGULAR_FILE, env);
                rootTree.append(".env.example", FileMode.REGULAR_FILE, envExample);
                rootTree.append("link-to-etc", FileMode.SYMLINK, link);
                rootTree.append("config", FileMode.TREE, configTreeId);
                rootTree.append("modules", FileMode.TREE, modulesTreeId);
                ObjectId rootTreeId = inserter.insert(rootTree);

                CommitBuilder commit = new CommitBuilder();
                commit.setTreeId(rootTreeId);
                PersonIdent ident = new PersonIdent("tester", "tester@example.com",
                        Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
                commit.setAuthor(ident);
                commit.setCommitter(ident);
                commit.setMessage("fixture");
                commitId = inserter.insert(commit);
                inserter.flush();
            }
        }

        GitTreeInspector inspector = new GitTreeInspector();
        List<TreeEntry> root = inspector.listDirectory(dir, commitId.getName(), "");
        Map<String, TreeEntry> byName = root.stream().collect(Collectors.toMap(TreeEntry::name, Function.identity()));

        assertEquals(6, root.size());

        TreeEntry readmeEntry = byName.get("README.md");
        assertEquals("FILE", readmeEntry.type());
        assertEquals(5L, readmeEntry.size());
        assertFalse(readmeEntry.sensitive());
        assertNull(readmeEntry.hasChildren());

        assertTrue(byName.get(".env").sensitive());
        assertFalse(byName.get(".env.example").sensitive());

        TreeEntry linkEntry = byName.get("link-to-etc");
        assertEquals("SYMLINK", linkEntry.type());
        assertEquals(11L, linkEntry.size());

        TreeEntry config = byName.get("config");
        assertEquals("DIR", config.type());
        assertTrue(config.hasChildren());
        assertNull(config.blobId());

        TreeEntry modules = byName.get("modules");
        assertEquals("DIR", modules.type());
        assertTrue(modules.hasChildren());

        List<TreeEntry> moduleChildren = inspector.listDirectory(dir, commitId.getName(), "modules");
        assertEquals(1, moduleChildren.size());
        TreeEntry sub = moduleChildren.get(0);
        assertEquals("SUBMODULE", sub.type());
        assertEquals(SUBMODULE_SHA, sub.blobId());
        assertNull(sub.size());

        List<TreeEntry> configChildren = inspector.listDirectory(dir, commitId.getName(), "config");
        assertEquals(1, configChildren.size());
        assertEquals("config/app.properties", configChildren.get(0).path());

        BizException notDir = assertThrows(BizException.class,
                () -> inspector.listDirectory(dir, commitId.getName(), "link-to-etc"));
        assertEquals(ErrorCode.PATH_FORBIDDEN, notDir.errorCode());

        BizException missing = assertThrows(BizException.class,
                () -> inspector.listDirectory(dir, commitId.getName(), "missing"));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());

        GitTreeInspector.TreeStats stats = inspector.stats(dir, commitId.getName());
        assertEquals(6, stats.fileCount());

        List<TreeEntry> all = inspector.listAllEntries(dir, commitId.getName());
        assertEquals(6, all.size());
        TreeEntry nestedProps = all.stream().filter(e -> e.path().equals("config/app.properties")).findFirst().orElseThrow();
        assertEquals("FILE", nestedProps.type());
        TreeEntry submoduleEntry = all.stream().filter(e -> e.path().equals("modules/sub")).findFirst().orElseThrow();
        assertEquals("SUBMODULE", submoduleEntry.type());
        TreeEntry symlinkEntry = all.stream().filter(e -> e.path().equals("link-to-etc")).findFirst().orElseThrow();
        assertEquals("SYMLINK", symlinkEntry.type());
        assertTrue(all.stream().noneMatch(e -> "DIR".equals(e.type())));

        TreeEntry found = inspector.findEntry(dir, commitId.getName(), "config/app.properties");
        assertEquals("FILE", found.type());
        assertEquals("app.properties", found.name());
        assertEquals("DIR", inspector.findEntry(dir, commitId.getName(), "config").type());
        assertNull(inspector.findEntry(dir, commitId.getName(), "missing"));

        assertEquals("a=b", new String(inspector.readBlob(dir, commitId.getName(), "config/app.properties"),
                StandardCharsets.UTF_8));
        BizException symlinkRead = assertThrows(BizException.class,
                () -> inspector.readBlob(dir, commitId.getName(), "link-to-etc"));
        assertEquals(ErrorCode.PATH_FORBIDDEN, symlinkRead.errorCode());
        BizException dirRead = assertThrows(BizException.class,
                () -> inspector.readBlob(dir, commitId.getName(), "config"));
        assertEquals(ErrorCode.PATH_FORBIDDEN, dirRead.errorCode());
        BizException missingRead = assertThrows(BizException.class,
                () -> inspector.readBlob(dir, commitId.getName(), "missing"));
        assertEquals(ErrorCode.NOT_FOUND, missingRead.errorCode());
    }
}
