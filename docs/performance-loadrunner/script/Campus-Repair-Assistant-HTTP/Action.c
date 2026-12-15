Action()
{
    // T01 Chroma/RAG状态
    web_reg_find("Text=\"code\":200", LAST);
    lr_start_transaction("T01_chroma_status");
    web_custom_request("rag_status",
        "URL=http://127.0.0.1:8081/api/knowledge/admin/rag/status",
        "Method=GET", "Resource=0", "RecContentType=application/json", "Mode=HTTP", LAST);
    lr_end_transaction("T01_chroma_status", LR_AUTO);

    // T02 故障分类
    web_reg_find("Text=\"code\":200", LAST);
    lr_start_transaction("T02_categories");
    web_custom_request("categories",
        "URL=http://127.0.0.1:8081/api/categories",
        "Method=GET", "Resource=0", "RecContentType=application/json", "Mode=HTTP", LAST);
    lr_end_transaction("T02_categories", LR_AUTO);

    // T03 工单列表
    web_reg_find("Text=\"orderNo\"", LAST);
    lr_start_transaction("T03_orders_my");
    web_custom_request("orders_my",
        "URL=http://127.0.0.1:8081/api/orders/my",
        "Method=GET", "Resource=0", "RecContentType=application/json", "Mode=HTTP", LAST);
    lr_end_transaction("T03_orders_my", LR_AUTO);

    // T04 自助诊断
    web_reg_find("Text=\"sessionId\"", LAST);
    lr_start_transaction("T04_diagnosis");
    web_custom_request("diagnosis",
        "URL=http://127.0.0.1:8081/api/knowledge/session",
        "Method=POST", "Resource=0", "RecContentType=application/json",
        "Body={\"question\":\"router red light\",\"conversationId\":\"\"}",
        "Mode=HTTP", LAST);
    lr_end_transaction("T04_diagnosis", LR_AUTO);

    return 0;
}