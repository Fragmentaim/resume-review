package cn.byfragments.resume.team.data;

import org.apache.ibatis.annotations.*;

import java.util.Set;
import java.util.UUID;

@Mapper
public interface TeamMapper {
    @Select("SELECT count(*) FROM resume_pages WHERE version_id=#{version}::uuid")
    int pageCount(String version);

    @Select("""
        SELECT coalesce(json_object_agg(block->>'id',
            json_build_object('blockId',block->>'id','pageNo',page_no,'quad',block->'quad')), '{}')::text
        FROM resume_pages CROSS JOIN LATERAL jsonb_array_elements(ocr_blocks) AS block
        WHERE version_id=#{version}::uuid
        """)
    String locations(String version);

    @Select("""
        SELECT block->>'id'
        FROM resume_pages CROSS JOIN LATERAL jsonb_array_elements(ocr_blocks) AS block
        WHERE version_id=#{version}::uuid
        """)
    Set<String> blockIds(String version);

    @Select("""
        SELECT coalesce(json_agg(json_build_object('page_no',page_no,'status',ocr_status,'blocks',ocr_blocks)
            ORDER BY page_no), '[]')::text
        FROM resume_pages WHERE version_id=#{version}::uuid AND page_no=coalesce(#{page}::bigint,page_no)
        """)
    String pages(String version, Integer page);

    @Select("""
        SELECT coalesce(json_agg(json_build_object('id',id,'versionId',version_id,'agentId',agent_id,
            'blockIds',block_ids,'problem',problem,'ignored',ignored,'createdAt',created_at)
            ORDER BY created_at, id), '[]')::text
        FROM annotations WHERE version_id=#{version}::uuid
        """)
    String annotations(String version);

    @Select("""
        SELECT coalesce(json_agg(json_build_object('id',id,'versionId',version_id,'jobTitle',job_title,
            'requirements',requirements,'createdAt',created_at)
            ORDER BY created_at, id), '[]')::text
        FROM job_matches WHERE version_id=#{version}::uuid
        """)
    String jobs(String version);

    @Update("UPDATE annotations SET ignored=#{ignored} WHERE version_id=#{version}::uuid AND id=#{id}")
    int ignore(String version, UUID id, boolean ignored);

    @Insert("""
        INSERT INTO annotations(version_id,id,agent_id,block_ids,problem,ignored,created_at)
        SELECT #{version}::uuid, id, #{role}, block_ids, problem, false, now()
        FROM jsonb_to_recordset(#{rows}::jsonb) AS batch(id uuid, block_ids jsonb, problem text)
        """)
    void annotate(String version, String role, String rows);

    @Insert("""
        INSERT INTO job_matches(version_id,id,job_title,requirements,created_at)
        VALUES(#{version}::uuid,#{id}::uuid,#{title},#{requirements}::jsonb,now())
        """)
    void match(String version, String id, String title, String requirements);
}
