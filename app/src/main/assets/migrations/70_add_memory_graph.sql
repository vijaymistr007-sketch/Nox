-- v70：记忆图谱（对齐 Operit 的 Memory / MemoryTag / MemoryLink / MemoryProperty / MemoryChunk）
-- 旧 knowledge_entries 数据导入 memories（spaceId='legacy'），旧表保留以便回滚。

CREATE TABLE IF NOT EXISTS memory_spaces (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    profileAutoUpdateEnabled INTEGER NOT NULL,
    profileAutoUpdateLocked INTEGER NOT NULL,
    createdAt INTEGER NOT NULL,
    updatedAt INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS memories (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    uuid TEXT NOT NULL,
    spaceId TEXT NOT NULL,
    title TEXT NOT NULL,
    content TEXT NOT NULL,
    contentType TEXT NOT NULL,
    source TEXT NOT NULL,
    credibility REAL NOT NULL,
    importance REAL NOT NULL,
    folderPath TEXT,
    documentPath TEXT,
    isDocumentNode INTEGER NOT NULL,
    chunkIndexFilePath TEXT,
    embedding BLOB,
    createdAt INTEGER NOT NULL,
    updatedAt INTEGER NOT NULL,
    lastAccessedAt INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS index_memories_spaceId ON memories (spaceId);
CREATE INDEX IF NOT EXISTS index_memories_folderPath ON memories (folderPath);
CREATE INDEX IF NOT EXISTS index_memories_title ON memories (title);
CREATE INDEX IF NOT EXISTS index_memories_updatedAt ON memories (updatedAt);

CREATE TABLE IF NOT EXISTS memory_tags (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    spaceId TEXT NOT NULL,
    name TEXT NOT NULL,
    parentId INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS index_memory_tags_spaceId_name ON memory_tags (spaceId, name);

CREATE TABLE IF NOT EXISTS memory_tag_cross_ref (
    memoryId INTEGER NOT NULL,
    tagId INTEGER NOT NULL,
    PRIMARY KEY (memoryId, tagId)
);

CREATE TABLE IF NOT EXISTS memory_links (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    spaceId TEXT NOT NULL,
    sourceId INTEGER NOT NULL,
    targetId INTEGER NOT NULL,
    type TEXT NOT NULL,
    weight REAL NOT NULL,
    description TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS index_memory_links_sourceId ON memory_links (sourceId);
CREATE INDEX IF NOT EXISTS index_memory_links_targetId ON memory_links (targetId);

CREATE TABLE IF NOT EXISTS memory_properties (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    memoryId INTEGER NOT NULL,
    key TEXT NOT NULL,
    value TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS index_memory_properties_memoryId ON memory_properties (memoryId);

CREATE TABLE IF NOT EXISTS memory_chunks (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    memoryId INTEGER NOT NULL,
    chunkIndex INTEGER NOT NULL,
    content TEXT NOT NULL,
    embedding BLOB
);
CREATE INDEX IF NOT EXISTS index_memory_chunks_memoryId ON memory_chunks (memoryId);

CREATE TABLE IF NOT EXISTS memory_auto_save_candidates (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    spaceId TEXT NOT NULL,
    chatId TEXT NOT NULL,
    messageId TEXT NOT NULL,
    content TEXT NOT NULL,
    status TEXT NOT NULL,
    createdAt INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS index_memory_auto_save_candidates_spaceId_status ON memory_auto_save_candidates (spaceId, status);
CREATE INDEX IF NOT EXISTS index_memory_auto_save_candidates_chatId ON memory_auto_save_candidates (chatId);

CREATE TABLE IF NOT EXISTS memory_search_settings (
    spaceId TEXT PRIMARY KEY NOT NULL,
    scoreMode TEXT NOT NULL,
    keywordWeight REAL NOT NULL,
    tagWeight REAL NOT NULL,
    vectorWeight REAL NOT NULL,
    edgeWeight REAL NOT NULL,
    autoSaveIntervalMinutes INTEGER NOT NULL,
    customRules TEXT NOT NULL,
    cloudEmbeddingEnabled INTEGER NOT NULL,
    cloudEmbeddingEndpoint TEXT NOT NULL,
    cloudEmbeddingApiKey TEXT NOT NULL,
    cloudEmbeddingModel TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS memory_extraction_settings (
    id INTEGER PRIMARY KEY NOT NULL,
    followChatModel INTEGER NOT NULL,
    providerId TEXT NOT NULL,
    model TEXT NOT NULL
);

INSERT OR IGNORE INTO memory_spaces (id, name, profileAutoUpdateEnabled, profileAutoUpdateLocked, createdAt, updatedAt)
VALUES ('default', '默认记忆空间', 1, 0, CAST(strftime('%s','now') AS INTEGER) * 1000, CAST(strftime('%s','now') AS INTEGER) * 1000);

INSERT OR IGNORE INTO memory_search_settings (spaceId, scoreMode, keywordWeight, tagWeight, vectorWeight, edgeWeight, autoSaveIntervalMinutes, customRules, cloudEmbeddingEnabled, cloudEmbeddingEndpoint, cloudEmbeddingApiKey, cloudEmbeddingModel)
VALUES ('default', 'BALANCED', 10.0, 0.0, 0.0, 0.4, 5, '', 0, '', '', '');

INSERT OR IGNORE INTO memory_extraction_settings (id, followChatModel, providerId, model)
VALUES (0, 1, '', '');

INSERT INTO memories (uuid, spaceId, title, content, contentType, source, credibility, importance, folderPath, isDocumentNode, createdAt, updatedAt, lastAccessedAt)
SELECT lower(hex(randomblob(16))), 'legacy', title, content, 'text/plain', 'legacy_knowledge', 0.5, 0.5, projectRoot, 0, createdAt, updatedAt, updatedAt
FROM knowledge_entries;
