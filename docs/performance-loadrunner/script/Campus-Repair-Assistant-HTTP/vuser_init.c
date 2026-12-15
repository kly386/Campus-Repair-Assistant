vuser_init()
{
    web_add_auto_header("Authorization", "Bearer <ADMIN_JWT_TOKEN>");
    web_add_auto_header("X-Client-Fingerprint", "loadrunner-sync");
    web_add_auto_header("Content-Type", "application/json; charset=utf-8");
    return 0;
}
