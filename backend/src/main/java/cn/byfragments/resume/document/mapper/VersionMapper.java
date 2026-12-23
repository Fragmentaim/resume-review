package cn.byfragments.resume.document.mapper;

import cn.byfragments.resume.document.dto.PageInfo;
import cn.byfragments.resume.document.entity.Version;
import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.UUID;

@Mapper
public interface VersionMapper extends BaseMapper<Version> {
    String VERSION = "id,document_id,storage_key,original_name,source,version_no,parent_version_id,name,created_at";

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
        INSERT INTO resume_versions(id,document_id,version_no,parent_version_id,source,original_name,storage_key,created_at)
        SELECT #{id},#{doc},#{number},#{parent},#{source},#{asset.originalName},#{asset.id},now()
        WHERE #{number}=1 OR EXISTS (SELECT 1 FROM resume_versions WHERE document_id=#{doc} AND id=#{parent})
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

    @Select(value = "DELETE FROM resume_versions WHERE id=#{id} RETURNING " + VERSION, affectData=true)
    Version removeVersion(UUID id);

    @Select(value = "DELETE FROM resume_versions WHERE document_id=#{doc} RETURNING " + VERSION, affectData=true)
    List<Version> removeVersions(UUID doc);
}
