package cn.byfragments.resume.document;

import cn.byfragments.resume.document.DocumentDetail.Document;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;

import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.UUID;

@Mapper
interface DocumentMapper {
    @Select("SELECT EXISTS (SELECT 1 FROM resume_versions WHERE storage_key=#{key})")
    boolean published(String key);

    String DOCUMENT = "d.id,d.title,d.current_version_id,d.created_at,d.updated_at";
    String VERSION = "id,document_id,storage_key,original_name,source,version_no,parent_version_id,name,created_at";

    @Select("SELECT " + DOCUMENT + """
        ,count(v.id) AS version_count FROM resume_documents d
        LEFT JOIN resume_versions v ON v.document_id=d.id
        WHERE d.owner_id=#{owner} GROUP BY d.id ORDER BY d.updated_at DESC,d.id DESC
        """)
    List<DocumentSummary> summaries(@Param("owner") UUID owner);

    @Select("SELECT " + DOCUMENT + " FROM resume_documents d WHERE d.owner_id=#{owner} AND d.id=#{id}")
    Document document(UUID owner, UUID id);

    @Select("SELECT " + VERSION + " FROM resume_versions WHERE document_id=#{id} ORDER BY version_no DESC")
    List<Version> versions(UUID id);

    @Select("""
        SELECT version_id,page_no,width,height,ocr_status FROM resume_pages
        WHERE version_id IN (SELECT id FROM resume_versions WHERE document_id=#{id}) ORDER BY page_no
        """)
    List<PageInfo> pages(UUID id);

    @Select("SELECT " + VERSION + " " + """
         FROM resume_versions WHERE id=#{id} AND document_id IN
         (SELECT id FROM resume_documents WHERE owner_id=#{owner})
        """)
    Version owned(UUID owner, UUID id);

    @Select("SELECT " + VERSION + " " + """
         FROM resume_versions WHERE document_id=#{doc} AND id=(
           SELECT coalesce(#{parent},current_version_id) FROM resume_documents
           WHERE id=#{doc} AND owner_id=#{owner})
        """)
    Version parent(UUID owner, UUID doc, UUID parent);

    @Select(value = """
        INSERT INTO resume_documents AS d(id,owner_id,title,current_version_id,created_at,updated_at)
        VALUES (gen_random_uuid(),#{owner},#{title},#{version},now(),now())
        RETURNING
        """ + DOCUMENT + ",1 AS version_count", affectData=true)
    DocumentSummary create(UUID owner, String title, UUID version);

    @Select(value = """
        INSERT INTO resume_versions(id,document_id,version_no,parent_version_id,source,original_name,storage_key,created_at)
        VALUES (#{id},#{doc},#{number},#{parent},#{source},#{asset.originalName},#{asset.id},now())
        RETURNING
        """ + VERSION, affectData=true)
    Version insertVersion(UUID id, UUID doc, int number, UUID parent, String source, Asset asset);

    @Insert("""
        <script>
        INSERT INTO resume_pages(version_id,page_no,width,height,ocr_status,ocr_job_id) VALUES
        <foreach collection="pages" item="p" separator=",">
          (#{version},#{p.no},#{p.width},#{p.height},'queued','')
        </foreach>
        </script>
        """)
    void insertPages(UUID version, List<Page> pages);

    @Select("SELECT id FROM resume_documents WHERE owner_id=#{owner} AND id=#{id} FOR UPDATE")
    UUID lockOwned(UUID owner, UUID id);

    @Select("SELECT current_version_id FROM resume_documents WHERE id=#{id} FOR UPDATE")
    UUID lock(UUID id);

    @Select("SELECT " + DOCUMENT + """
         FROM resume_documents d WHERE d.owner_id=#{owner}
         AND d.id=(SELECT document_id FROM resume_versions WHERE id=#{version}) FOR UPDATE
        """)
    Document lockForVersion(UUID owner, UUID version);

    @Select("""
        SELECT max(version_no)+1 FROM resume_versions WHERE document_id=#{documentId}
        HAVING bool_or(id=#{id})
        """)
    Integer nextNumber(Version parent);

    @Update("""
        UPDATE resume_documents SET current_version_id=#{version},updated_at=now()
        WHERE id=#{doc} AND EXISTS (SELECT 1 FROM resume_versions WHERE id=#{version} AND document_id=#{doc})
        """)
    int selectVersion(UUID doc, UUID version);

    @Update("UPDATE resume_documents SET title=#{title},updated_at=now() WHERE id=#{id} AND owner_id=#{owner}")
    int renameDocument(UUID owner, UUID id, String title);

    @Update("""
        UPDATE resume_versions v SET name=#{name} FROM resume_documents d
        WHERE v.id=#{id} AND v.document_id=d.id AND d.owner_id=#{owner}
        """)
    int renameVersion(UUID owner, UUID id, String name);

    record Removal(UUID id, UUID parent, UUID fallback) {}

    @Select("""
        SELECT id, parent_version_id AS parent, coalesce(parent_version_id, (
            SELECT id FROM resume_versions WHERE document_id=#{doc} AND id<>#{id}
            ORDER BY version_no DESC LIMIT 1
        )) AS fallback
        FROM resume_versions WHERE id=#{id} AND document_id=#{doc}
        """)
    Removal removal(UUID doc, UUID id);

    @Update("UPDATE resume_versions SET parent_version_id=#{parent} WHERE parent_version_id=#{id}")
    void reparent(Removal target);

    @Select(value = "DELETE FROM resume_versions WHERE id=#{id} RETURNING " + VERSION, affectData=true)
    Version removeVersion(UUID id);

    @Select(value = "DELETE FROM resume_versions WHERE document_id=#{doc} RETURNING " + VERSION, affectData=true)
    List<Version> removeVersions(UUID doc);

    @Delete("DELETE FROM resume_documents WHERE id=#{id}")
    void removeDocument(UUID id);
}
