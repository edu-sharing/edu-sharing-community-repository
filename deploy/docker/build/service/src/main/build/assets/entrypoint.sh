#!/bin/bash
[[ -n $DEBUG ]] && set -x
set -eu

########################################################################################################################

my_admin_pass="${REPOSITORY_SERVICE_ADMIN_PASS:-admin}"
my_admin_pass_md4="$(printf '%s' "$my_admin_pass" | iconv -t utf16le | openssl md4 -provider legacy | awk '{ print $2 }')"

my_bind="${REPOSITORY_SERVICE_BIND:-"0.0.0.0"}"

my_prot_external="${REPOSITORY_SERVICE_PROT_EXTERNAL:-http}"
my_host_external="${REPOSITORY_SERVICE_HOST_EXTERNAL:-repository.127.0.0.1.nip.io}"
my_port_external="${REPOSITORY_SERVICE_PORT_EXTERNAL:-8100}"
my_path_external="${REPOSITORY_SERVICE_PATH_EXTERNAL:-/edu-sharing}"
my_base_external="${my_prot_external}://${my_host_external}:${my_port_external}${my_path_external}"
my_auth_external="${my_base_external}/services/authentication"
my_pool_external="${REPOSITORY_SERVICE_POOL_EXTERNAL:-200}"
my_max_http_request_header_size="${REPOSITORY_SERVICE_REQUEST_HEADER_SIZE:-8192}"
my_wait_external="${REPOSITORY_SERVICE_WAIT_EXTERNAL:--1}"
my_proxy_buffer_size="${REPOSITORY_SERVICE_PROXY_BUFFER_SIZE:-65536}"

my_home_appid="${REPOSITORY_SERVICE_HOME_APPID:-local}"
my_home_auth="${REPOSITORY_SERVICE_HOME_AUTH:-}"
my_home_auth_external="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL:-false}"
my_home_auth_external_login="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGIN:-$my_path_external/shibboleth}"

my_home_auth_external_logout="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGOUT:-/Shibboleth.sso/Logout}"
my_home_auth_external_logout_destroy_session="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGOUT_DESTROY_SESSION:-"false"}"
my_home_auth_external_logout_redirect="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGOUT_REDIRECT:-"false"}"
my_home_auth_external_logout_redirect_url="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGOUT_REDIRECT_URL:-$my_base_external}"

my_home_auth_external_login_providers_url="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGIN_PROVIDERS_URL:-}"
my_home_auth_external_login_provider_target_url="${REPOSITORY_SERVICE_HOME_AUTH_EXTERNAL_LOGIN_PROVIDER_TARGET_URL:-}"
my_home_provider="${REPOSITORY_SERVICE_HOME_PROVIDER:-}"
my_home_url_dynamic="${REPOSITORY_SERVICE_HOME_URL_DYNAMIC:-}"
my_home_cookie_attr="${REPOSITORY_SERVICE_HOME_COOKIE_ATTRIBUTES:-}"
my_home_custom_html_headers="${REPOSITORY_SERVICE_HOME_CUSTOM_HTML_HEADERS:-}"

my_allow_origin="${REPOSITORY_SERVICE_ALLOW_ORIGIN:-}"
if [[ ! -z "$my_allow_origin" ]]; then
  my_allow_origin=",${my_allow_origin}"
fi

my_host_internal="${REPOSITORY_SERVICE_HOST_INTERNAL:-repository-service}"
my_port_internal="${REPOSITORY_SERVICE_PORT_INTERNAL:-8080}"
my_pool_internal="${REPOSITORY_SERVICE_POOL_INTERNAL:-200}"
my_wait_internal="${REPOSITORY_SERVICE_WAIT_INTERNAL:--1}"

my_mail_from="${REPOSITORY_SERVICE_MAIL_FROM:-}"
my_mail_addreplyto="${REPOSITORY_SERVICE_MAIL_ADDREPLYTO:-}"
my_mail_register_receiver="${REPOSITORY_SERVICE_MAIL_REGISTER_RECEIVER:-}"
my_mail_report_receiver="${REPOSITORY_SERVICE_MAIL_REPORT_RECEIVER:-}"
my_mail_server_smtp_host="${REPOSITORY_SERVICE_MAIL_SERVER_SMTP_HOST:-}"
my_mail_server_smtp_port="${REPOSITORY_SERVICE_MAIL_SERVER_SMTP_PORT:-}"
my_mail_server_smtp_username="${REPOSITORY_SERVICE_MAIL_SERVER_SMTP_USERNAME:-}"
my_mail_server_smtp_password="${REPOSITORY_SERVICE_MAIL_SERVER_SMTP_PASSWORD:-}"
my_mail_server_smtp_authtype="${REPOSITORY_SERVICE_MAIL_SERVER_SMTP_AUTHTYPE:-}"

my_http_client_disablesni4hosts="${REPOSITORY_SERVICE_HTTP_CLIENT_DISABLE_SNI4HOSTS:-}"
my_http_client_proxy_host="${REPOSITORY_SERVICE_HTTP_CLIENT_PROXY_HOST:-}"
my_http_client_proxy_nonproxyhosts="${REPOSITORY_SERVICE_HTTP_CLIENT_PROXY_NONPROXYHOSTS:-}"
my_http_client_proxy_proxyhost="${REPOSITORY_SERVICE_HTTP_CLIENT_PROXY_PROXYHOST:-}"
my_http_client_proxy_proxypass="${REPOSITORY_SERVICE_HTTP_CLIENT_PROXY_PROXYPASS:-}"
my_http_client_proxy_proxyport="${REPOSITORY_SERVICE_HTTP_CLIENT_PROXY_PROXYPORT:-}"
my_http_client_proxy_proxyuser="${REPOSITORY_SERVICE_HTTP_CLIENT_PROXY_PROXYUSER:-}"

my_reverse_proxy="${REPOSITORY_SERVICE_REVERSE_PROXY:-}"

my_http_server_csp_connect="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_CONNECT:-}"
my_http_server_csp_default="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_DEFAULT:-}"
my_http_server_csp_font="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_FONT:-}"
my_http_server_csp_frame="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_FRAME:-}"
my_http_server_csp_framesrc="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_FRAMESRC:-}"
my_http_server_csp_img="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_IMG:-}"
my_http_server_csp_media="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_MEDIA:-}"
my_http_server_csp_object="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_OBJECT:-}"
my_http_server_csp_script="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_SCRIPT:-}"
my_http_server_csp_style="${REPOSITORY_SERVICE_HTTP_SERVER_CSP_STYLE:-}"

my_http_server_session_timeout="${REPOSITORY_SERVICE_HTTP_SERVER_SESSION_TIMEOUT:-60}"

my_http_accesslog_enabled="${REPOSITORY_SERVICE_HTTP_ACCESSLOG_ENABLED:-}"
my_http_jvmroute="${REPOSITORY_SERVICE_HTTP_JVMROUTE:-}"

my_jobs_primary_hostname="${REPOSITORY_SERVICE_JOBS_PRIMARY_HOSTNAME:-}"

# OAuth2 authorization server: "true"/"false" (empty = keep the default). The clients are read from the variables
# REPOSITORY_SERVICE_OAUTH2_CLIENT_<NAME> (one JSON object each), see write_oauth2_clients_block. The allowed Client ID Metadata
# Documents are read from REPOSITORY_SERVICE_OAUTH2_CIMD_<NAME> (one JSON object each: clientId, resources, scopes), same function
my_oauth2_enabled="${REPOSITORY_SERVICE_OAUTH2_ENABLED:-}"
# Where the authorization server tracks single use of tokens, proofs and assertions: "auto", "redis" or "memory" (empty = keep the
# default "auto"); a cluster without conf/redisson.yaml does not start with "auto" or "redis", set "memory" for a single node
my_oauth2_replay_store="${REPOSITORY_SERVICE_OAUTH2_REPLAY_STORE:-}"
# Longest life of a refresh token of a public client, counted from the authorization, as a duration such as "30d" (empty = keep the default)
my_oauth2_public_client_refresh_token_max_age="${REPOSITORY_SERVICE_OAUTH2_PUBLIC_CLIENT_REFRESH_TOKEN_MAX_AGE:-}"

cache_cluster="${CACHE_CLUSTER:-false}"
cache_database="${CACHE_DATABASE:-0}"
cache_host="${CACHE_HOST:-}"
cache_port="${CACHE_PORT:-}"

repository_database_driv="${REPOSITORY_DATABASE_DRIV:-"org.postgresql.Driver"}"
repository_database_host="${REPOSITORY_DATABASE_HOST:-repository-database}"
repository_database_name="${REPOSITORY_DATABASE_NAME:-repository}"
repository_database_opts="${REPOSITORY_DATABASE_OPTS:-}"
repository_database_pass="${REPOSITORY_DATABASE_PASS:-repository}"
repository_database_pool_max="${REPOSITORY_DATABASE_POOL_MAX:-80}"
repository_database_pool_sql="${REPOSITORY_DATABASE_POOL_SQL:-SELECT 1}"
repository_database_port="${REPOSITORY_DATABASE_PORT:-5432}"
repository_database_prot="${REPOSITORY_DATABASE_PROT:-"postgresql"}"
repository_database_user="${REPOSITORY_DATABASE_USER:-repository}"
repository_database_jdbc="jdbc:${repository_database_prot}://${repository_database_host}:${repository_database_port}/${repository_database_name}${repository_database_opts}"

repository_transform_host="${REPOSITORY_TRANSFORM_HOST:-}"
repository_transform_port="${REPOSITORY_TRANSFORM_PORT:-}"
repository_transform_aio_host="${REPOSITORY_TRANSFORM_AIO_HOST:-}"
repository_transform_aio_port="${REPOSITORY_TRANSFORM_AIO_PORT:-}"
repository_transform_es_host="${REPOSITORY_TRANSFORM_ES_HOST:-}"
repository_transform_es_port="${REPOSITORY_TRANSFORM_ES_PORT:-}"

catSConf="tomcat/conf/server.xml"
catCConf="tomcat/conf/Catalina/localhost/edu-sharing.xml"
catEduWConf="tomcat/webapps/edu-sharing/WEB-INF/web.xml"
catAlfWConf="tomcat/webapps/alfresco/WEB-INF/web.xml"
catAlfLog="tomcat/webapps/alfresco/WEB-INF/log4j2-alfresco.properties"

eduCConf="tomcat/shared/classes/config/defaults/client.config.xml"
eduCConfX="tomcat/shared/classes/config/defaults/client.config.override.xml"

alfProps="tomcat/shared/classes/config/cluster/alfresco-global.properties"
eduSConf="tomcat/shared/classes/config/cluster/edu-sharing.deployment.conf"
homeProp="tomcat/shared/classes/config/cluster/applications/homeApplication.properties.xml"

alfExt="tomcat/shared/classes/alfresco/extension"

### Wait ###############################################################################################################

[[ -n "${cache_host}" && -n "${cache_port}" ]] && {

  until wait-for-it "${cache_host}:${cache_port}" -t 3; do sleep 1; done

  [[ "${cache_cluster}" == "true" ]] && {
    until [[ $(redis-cli --cluster info "${cache_host}" "${cache_port}" | grep '[OK]' | cut -d ' ' -f5) -gt 1 ]]; do
      echo >&2 "Waiting for ${cache_host} ..."
      sleep 3
    done
  }

}

until wait-for-it "${repository_database_host}:${repository_database_port}" -t 3; do sleep 1; done

until PGPASSWORD="${repository_database_pass}" \
  psql -h "${repository_database_host}" -p "${repository_database_port}" -U "${repository_database_user}" -d "${repository_database_name}" -c '\q'; do
  echo >&2 "Waiting for ${repository_database_host} ..."
  sleep 3
done

echo "executing updates ..."
./bin/updates/updates.sh

# jodconverter
[[ -n "${repository_transform_host}" && -n "${repository_transform_port}" ]] && {
  until wait-for-it "${repository_transform_host}:${repository_transform_port}" -t 3; do sleep 1; done
}

# core aio transformer
[[ -n "${repository_transform_aio_host}" && -n "${repository_transform_aio_port}" ]] && {
  until wait-for-it "${repository_transform_aio_host}:${repository_transform_aio_port}" -t 3; do sleep 1; done
}

# edu-sharing custom transformer
[[ -n "${repository_transform_es_host}" && -n "${repository_transform_es_port}" ]] && {
  until wait-for-it "${repository_transform_es_host}:${repository_transform_es_port}" -t 3; do sleep 1; done
}

### config #############################################################################################################

[[ -f "${eduCConfX}" ]] && {
  cp "${eduCConfX}" "${eduCConf}"
}


if [[ -f tomcat/shared/classes/config/defaults/project-version.json ]]; then
  versionFile="tomcat/shared/classes/config/defaults/project-version.json"
else
  versionFile="tomcat/shared/classes/config/defaults/repository-version.json"
fi

configs=(cluster node)
for config in "${configs[@]}"; do
  if [[ ! -f tomcat/shared/classes/config/$config/version.json ]]; then
    mkdir -p tomcat/shared/classes/config/$config
    for jar in tomcat/shared/assets/$config/*.jar; do
      if [[ -f $jar ]]; then
        unzip -o $jar -d tomcat/shared/classes/config/$config -x 'META-INF/*'
      fi
    done

    cp "${versionFile}" tomcat/shared/classes/config/$config/version.json
    cp "${versionFile}" tomcat/shared/classes/config/$config/version.json.$(date +%d-%m-%Y_%H-%M-%S)

  else
      cmp -s "${versionFile}" tomcat/shared/classes/config/$config/version.json || {
        cp "${versionFile}" tomcat/shared/classes/config/$config/version.json
        cp "${versionFile}" tomcat/shared/classes/config/$config/version.json.$(date +%d-%m-%Y_%H-%M-%S)
      }
  fi
done

reinstall.sh

########################################################################################################################

export CATALINA_OUT="/dev/stdout"

export CATALINA_OPTS="-Dfile.encoding=UTF-8 $CATALINA_OPTS"
export CATALINA_OPTS="-Duser.country=DE $CATALINA_OPTS"
export CATALINA_OPTS="-Duser.language=de $CATALINA_OPTS"

export CATALINA_OPTS="-Dorg.xml.sax.parser=com.sun.org.apache.xerces.internal.parsers.SAXParser $CATALINA_OPTS"
export CATALINA_OPTS="-Djavax.xml.parsers.DocumentBuilderFactory=com.sun.org.apache.xerces.internal.jaxp.DocumentBuilderFactoryImpl $CATALINA_OPTS"
export CATALINA_OPTS="-Djavax.xml.parsers.SAXParserFactory=com.sun.org.apache.xerces.internal.jaxp.SAXParserFactoryImpl $CATALINA_OPTS"

export CATALINA_OPTS="-Djavax.xml.transform.TransformerFactory=com.sun.org.apache.xalan.internal.xsltc.trax.TransformerFactoryImpl $CATALINA_OPTS"
export CATALINA_OPTS="-Djavax.xml.validation.SchemaFactory:http://www.w3.org/2001/XMLSchema=com.sun.org.apache.xerces.internal.jaxp.validation.XMLSchemaFactory $CATALINA_OPTS"

# hazelcast 5.3
export CATALINA_OPTS="--add-modules java.se --add-exports java.base/jdk.internal.ref=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --add-opens java.management/sun.management=ALL-UNNAMED --add-opens jdk.management/com.sun.management.internal=ALL-UNNAMED $CATALINA_OPTS"

# bitnami backport
export CATALINA_OPTS="-Djava.awt.headless=true -Djava.net.preferIPv4Stack=true -Djava.net.preferIPv4Addresses=true -XX:+UseG1GC $CATALINA_OPTS"

xmlstarlet ed -L \
  -d '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]/@hostConfigClass' \
  -i '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]' -t attr -n 'hostConfigClass' -v 'org.edu_sharing.catalina.startup.OrderedHostConfig' \
  ${catSConf}

xmlstarlet ed -L \
  -d '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]/Valve[@className="org.apache.catalina.valves.ErrorReportValve"]' \
  -s '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]' -t elem -n 'Valve' -v '' \
  --var valve '$prev' \
  -i '$valve' -t attr -n "className" -v "org.apache.catalina.valves.ErrorReportValve" \
  -i '$valve' -t attr -n "showReport" -v "false" \
  -i '$valve' -t attr -n "showServerInfo" -v "false" \
  ${catSConf}

xmlstarlet ed -L \
  -d '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]/Valve[@className="org.apache.catalina.valves.AccessLogValve"]' \
  ${catSConf}

[[ -n $my_http_jvmroute ]] && {
  xmlstarlet ed -L \
    -i '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]]' -t attr -n 'jvmRoute' -v "${my_http_jvmroute}" \
    ${catSConf}
}

[[ -n $my_http_accesslog_enabled ]] && {
  xmlstarlet ed -L \
    -s '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]' -t elem -n 'Valve' -v '' \
    --var valve '$prev' \
    -i '$valve' -t attr -n "className" -v "org.edu_sharing.catalina.valves.StdoutAccessLogValve" \
    -i '$valve' -t attr -n "pattern" -v "%h %l %u %t &quot;%r&quot; %s %b" \
    ${catSConf}
}

if ! xmlstarlet sel -t -v '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]/Valve[@className="org.edu_sharing.catalina.valves.SemicolonPathTraversalValve"]/@className' "${catSConf}" | grep -q .; then
    xmlstarlet ed -L \
        -s '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]' -t elem -n 'Valve' \
        -i '/Server/Service[@name="Catalina"]/Engine[@name="Catalina"]/Host[@name="localhost"]/Valve[last()]' -t attr -n "className" -v "org.edu_sharing.catalina.valves.SemicolonPathTraversalValve" \
        "${catSConf}"
fi


xmlstarlet ed -L \
  -d '/Server/Service[@name="Catalina"]/Connector' \
  -s '/Server/Service[@name="Catalina"]' -t elem -n 'Connector' -v '' \
  --var internal '$prev' \
  -i '$internal' -t attr -n "address" -v "${my_bind}" \
  -i '$internal' -t attr -n "port" -v "8080" \
  -i '$internal' -t attr -n "scheme" -v "http" \
  -i '$internal' -t attr -n "protocol" -v "org.apache.coyote.http11.Http11NioProtocol" \
  -i '$internal' -t attr -n "connectionTimeout" -v "${my_wait_internal}" \
  -i '$internal' -t attr -n "maxThreads" -v "${my_pool_internal}" \
  -s '/Server/Service[@name="Catalina"]' -t elem -n 'Connector' -v '' \
  --var external1 '$prev' \
  -i '$external1' -t attr -n "address" -v "${my_bind}" \
  -i '$external1' -t attr -n "port" -v "8081" \
  -i '$external1' -t attr -n "scheme" -v "${my_prot_external}" \
  -i '$external1' -t attr -n "protocol" -v "org.apache.coyote.http11.Http11NioProtocol" \
  -i '$external1' -t attr -n "connectionTimeout" -v "${my_wait_external}" \
  -i '$external1' -t attr -n "maxThreads" -v "${my_pool_external}" \
  -i '$external1' -t attr -n "maxHttpRequestHeaderSize" -v "${my_max_http_request_header_size}" \
  -s '/Server/Service[@name="Catalina"]' -t elem -n 'Connector' -v '' \
  --var external2 '$prev' \
  -i '$external2' -t attr -n "address" -v "${my_bind}" \
  -i '$external2' -t attr -n "port" -v "8009" \
  -i '$external2' -t attr -n "scheme" -v "${my_prot_external}" \
  -i '$external2' -t attr -n "protocol" -v "org.apache.coyote.ajp.AjpNioProtocol" \
  -i '$external2' -t attr -n "URIEncoding" -v "UTF-8" \
  -i '$external2' -t attr -n "connectionTimeout" -v "${my_wait_external}" \
  -i '$external2' -t attr -n "maxThreads" -v "${my_pool_external}" \
  -i '$external2' -t attr -n "secretRequired" -v "false" \
  -i '$external2' -t attr -n "tomcatAuthentication" -v "false" \
  -i '$external2' -t attr -n "allowedRequestAttributesPattern" -v ".*" \
  -i '$external2' -t attr -n "packetSize" -v "${my_proxy_buffer_size}" \
  ${catSConf}

# Always remove a previously configured Redisson session manager and its config, because the container filesystem
# survives restarts and stale state would otherwise point to a missing or outdated redisson.yaml.
xmlstarlet ed -L \
  -d '/Context/Manager[@className="org.redisson.tomcat.RedissonSessionManager"]' \
  ${catCConf}
rm -f tomcat/conf/redisson.yaml

[[ -n "${cache_host}" && -n "${cache_port}" ]] && {
  xmlstarlet ed -L \
    -s '/Context' -t elem -n "Manager" -v "" \
    --var redis '$prev' \
    -i '$redis' -t attr -n "className" -v "org.redisson.tomcat.RedissonSessionManager" \
    -i '$redis' -t attr -n "configPath" -v "tomcat/conf/redisson.yaml" \
    -i '$redis' -t attr -n "readMode" -v "REDIS" \
    -i '$redis' -t attr -n "updateMode" -v "DEFAULT" \
    -i '$redis' -t attr -n "broadcastSessionEvents" -v "true" \
    -i '$redis' -t attr -n "broadcastSessionUpdates" -v "false" \
    ${catCConf}

  # Write the file in one go (single redirect), never append
  {
    if [[ "${cache_cluster}" == "true" ]]; then
      echo "clusterServersConfig:"
      echo "  nodeAddresses:"
      echo "    - \"redis://${cache_host}:${cache_port}\""
    else
      echo "singleServerConfig:"
      echo "  address: \"redis://${cache_host}:${cache_port}\""
      echo "  database: ${cache_database}"
    fi
    echo "codec: !<org.edu_sharing.redisson.Kryo5Codec> {}"
  } >tomcat/conf/redisson.yaml
}

### Alfresco platform ##################################################################################################

sed -i -r 's|^[#]*\s*dir\.root=.*|dir.root='"$ALF_HOME/alf_data"'|' "${alfProps}"
grep -q '^[#]*\s*dir\.root=' "${alfProps}" || echo "dir.root=$ALF_HOME/alf_data" >>"${alfProps}"

sed -i -r 's|^[#]*\s*dir\.keystore=.*|dir.keystore='"$ALF_HOME/${alfExt}/keystore"'|' "${alfProps}"
grep -q '^[#]*\s*dir\.keystore=' "${alfProps}" || echo "dir.keystore=$ALF_HOME/${alfExt}/keystore" >>"${alfProps}"

sed -i -r 's|^[#]*\s*img\.root=.*|img.root=/usr|' "${alfProps}"
grep -q '^[#]*\s*img\.root=' "${alfProps}" || echo 'img.root=/usr' >>"${alfProps}"

sed -i -r 's|^[#]*\s*img\.gslib=.*|img.gslib=/usr/bin|' "${alfProps}"
grep -q '^[#]*\s*img\.gslib=' "${alfProps}" || echo 'img.gslib=/usr/bin' >>"${alfProps}"

sed -i -r 's|^[#]*\s*exiftool\.dyn=.*|exiftool.dyn=/usr/bin|' "${alfProps}"
grep -q '^[#]*\s*exiftool\.dyn=' "${alfProps}" || echo 'exiftool.dyn=/usr/bin' >>"${alfProps}"

sed -i -r 's|^[#]*\s*exiftool\.exe=.*|exiftool.exe=${exiftool.dyn}/exiftool|' "${alfProps}"
grep -q '^[#]*\s*exiftool\.exe=' "${alfProps}" || echo 'exiftool.exe=${exiftool.dyn}/exiftool' >>"${alfProps}"

#sed -i -r 's|^[#]*\s*ffmpeg\.dyn=.*|ffmpeg.dyn=/usr/bin|' "${alfProps}"
#grep -q '^[#]*\s*ffmpeg\.dyn=' "${alfProps}" || echo 'ffmpeg.dyn=/usr/bin' >>"${alfProps}"

#sed -i -r 's|^[#]*\s*ffmpeg\.exe=.*|ffmpeg.exe=${ffmpeg.dyn}/ffmpeg|' "${alfProps}"
#grep -q '^[#]*\s*ffmpeg\.exe=' "${alfProps}" || echo 'ffmpeg.exe=${ffmpeg.dyn}/ffmpeg' >>"${alfProps}"

sed -i -r 's|^[#]*\s*img\.dyn=.*|img.dyn=/usr/bin|' "${alfProps}"
grep -q '^[#]*\s*img\.dyn=' "${alfProps}" || echo 'img.dyn=/usr/bin' >>"${alfProps}"

sed -i -r 's|^[#]*\s*img\.exe=.*|img.exe=${img.dyn}/convert|' "${alfProps}"
grep -q '^[#]*\s*img\.exe=' "${alfProps}" || echo 'img.exe=${img.dyn}/convert' >>"${alfProps}"

sed -i -r 's|^[#]*\s*alfresco_user_store\.adminpassword=.*|alfresco_user_store.adminpassword='"${my_admin_pass_md4}"'|' "${alfProps}"
grep -q '^[#]*\s*alfresco_user_store\.adminpassword=' "${alfProps}" || echo "alfresco_user_store.adminpassword=${my_admin_pass_md4}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*db\.driver=.*|db.driver='"${repository_database_driv}"'|' "${alfProps}"
grep -q '^[#]*\s*db\.driver=' "${alfProps}" || echo "db.driver=${repository_database_driv}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*db\.url=.*|db.url='"${repository_database_jdbc}"'|' "${alfProps}"
grep -q '^[#]*\s*db\.url=' "${alfProps}" || echo "db.url=${repository_database_jdbc}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*db\.username=.*|db.username='"${repository_database_user}"'|' "${alfProps}"
grep -q '^[#]*\s*db\.username=' "${alfProps}" || echo "db.username=${repository_database_user}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*db\.password=.*|db.password='"${repository_database_pass}"'|' "${alfProps}"
grep -q '^[#]*\s*db\.password=' "${alfProps}" || echo "db.password=${repository_database_pass}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*db\.pool\.max=.*|db.pool.max='"${repository_database_pool_max}"'|' "${alfProps}"
grep -q '^[#]*\s*db\.pool\.max=' "${alfProps}" || echo "db.pool.max=${repository_database_pool_max}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*db\.pool\.validate\.query=.*|db.pool.validate.query='"${repository_database_pool_sql}"'|' "${alfProps}"
grep -q '^[#]*\s*db\.pool\.validate\.query=' "${alfProps}" || echo "db.pool.validate.query=${repository_database_pool_sql}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*alfresco\.protocol=.*|alfresco.protocol='"${my_prot_external}"'|' "${alfProps}"
grep -q '^[#]*\s*alfresco\.protocol=' "${alfProps}" || echo "alfresco.protocol=${my_prot_external}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*alfresco\.host=.*|alfresco.host='"${my_host_external}"'|' "${alfProps}"
grep -q '^[#]*\s*alfresco\.host=' "${alfProps}" || echo "alfresco.host=${my_host_external}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*alfresco\.port=.*|alfresco.port='"${my_port_external}"'|' "${alfProps}"
grep -q '^[#]*\s*alfresco\.port=' "${alfProps}" || echo "alfresco.port=${my_port_external}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*alfresco-pdf-renderer\.root=.*|alfresco-pdf-renderer.root='"$ALF_HOME/common/alfresco-pdf-renderer"'|' "${alfProps}"
grep -q '^[#]*\s*alfresco-pdf-renderer\.root=' "${alfProps}" || echo "alfresco-pdf-renderer.root=$ALF_HOME/common/alfresco-pdf-renderer" >>"${alfProps}"

sed -i -r 's|^[#]*\s*alfresco-pdf-renderer\.exe=.*|alfresco-pdf-renderer.exe=${alfresco-pdf-renderer.root}/alfresco-pdf-renderer|' "${alfProps}"
grep -q '^[#]*\s*alfresco-pdf-renderer\.exe=' "${alfProps}" || echo 'alfresco-pdf-renderer.exe=${alfresco-pdf-renderer.root}/alfresco-pdf-renderer' >>"${alfProps}"

sed -i -r 's|^[#]*\s*local\.transform\.pipeline\.config\.dir=.*|local.transform.pipeline.config.dir='"$ALF_HOME/tomcat/shared/classes/config/defaults/transform/pipelines|" "${alfProps}"
grep -q '^[#]*\s*local\.transform\.pipeline\.config\.dir=' "${alfProps}" || echo "local.transform.pipeline.config.dir=$ALF_HOME/tomcat/shared/classes/config/defaults/transform/pipelines" >>"${alfProps}"
# fix: Error reading /opt/alfresco/tomcat/shared/classes/config/defaults/transform/pipelines/.gitkeep
rm -f "$ALF_HOME/tomcat/shared/classes/config/defaults/transform/pipelines/.gitkeep"

sed -i -r 's|^[#]*\s*ooo\.exe=.*|ooo.exe=|' "${alfProps}"
grep -q '^[#]*\s*ooo\.exe=' "${alfProps}" || echo "ooo.exe=" >>"${alfProps}"

sed -i -r 's|^[#]*\s*ooo\.port=.*|ooo.port='"${repository_transform_port}"'|' "${alfProps}"
grep -q '^[#]*\s*ooo\.port=' "${alfProps}" || echo "ooo.port=${repository_transform_port}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*share\.protocol=.*|share.protocol='"${my_prot_external}"'|' "${alfProps}"
grep -q '^[#]*\s*share\.protocol=' "${alfProps}" || echo "share.protocol=${my_prot_external}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*share\.host=.*|share.host='"${my_host_external}"'|' "${alfProps}"
grep -q '^[#]*\s*share\.host=' "${alfProps}" || echo "share.host=${my_host_external}" >>"${alfProps}"

sed -i -r 's|^[#]*\s*share\.port=.*|share.port='"${my_port_external}"'|' "${alfProps}"
grep -q '^[#]*\s*share\.port=' "${alfProps}" || echo "share.port=${my_port_external}" >>"${alfProps}"

# apache solr is no longer part of the deployment: remove stale connection settings that persist in existing config volumes
sed -i -r '/^\s*solr\.(host|port)=/d' "${alfProps}"

# the elastic tracker uses the alfresco solr tracking webscripts without credentials, this requires secureComms=none
# (alfresco default is https, which makes the webscripts answer with 403 Forbidden)
sed -i -r 's|^[#]*\s*solr\.secureComms=.*|solr.secureComms=none|' "${alfProps}"
grep -q '^[#]*\s*solr\.secureComms=' "${alfProps}" || echo "solr.secureComms=none" >>"${alfProps}"

#sed -i -r 's|^[#]*\s*messaging\.broker\.url=.*|messaging.broker.url=failover:(nio://repository-activemq:61616)?timeout=3000\&jms.useCompression=true|' "${alfProps}"
#grep -q '^[#]*\s*messaging\.broker\.url=' "${alfProps}" || echo "messaging.broker.url=failover:(nio://repository-activemq:61616)?timeout=3000\&jms.useCompression=true" >>"${alfProps}"

sed -i -r 's|^[#]*\s*repo\.event2\.enabled=.*|repo.event2.enabled=false|' "${alfProps}"
grep -q '^[#]*\s*repo\.event2\.enabled=' "${alfProps}" || echo "repo.event2.enabled=false" >>"${alfProps}"

sed -i -r 's|^[#]*\s*messaging\.subsystem\.autoStart=.*|messaging.subsystem.autoStart=false|' "${alfProps}"
grep -q '^[#]*\s*messaging\.subsystem\.autoStart=' "${alfProps}" || echo "messaging.subsystem.autoStart=false" >>"${alfProps}"

sed -i -r 's|^[#]*\s*localTransform\.edu-sharing\.url=.*|localTransform.edu-sharing.url=http://'"${repository_transform_es_host}"':'"${repository_transform_es_port}"'/|' "${alfProps}"
grep -q '^[#]*\s*localTransform\.edu-sharing\.url=' "${alfProps}" || echo "localTransform.edu-sharing.url=http://${repository_transform_es_host}:${repository_transform_es_port}/" >>"${alfProps}"

sed -i -r 's|^[#]*\s*localTransform\.core-aio\.url=.*|localTransform.core-aio.url=http://'"${repository_transform_aio_host}"':'"${repository_transform_aio_port}"'/|' "${alfProps}"
grep -q '^[#]*\s*localTransform\.core-aio\.url=' "${alfProps}" || echo "localTransform.core-aio.url=http://${repository_transform_aio_host}:${repository_transform_aio_port}/" >>"${alfProps}"

xmlstarlet ed -L \
  -s '_:web-app/_:filter[_:filter-name="X509AuthFilter"]' -t elem -n "init-param" -v '' \
  --var param '$prev' \
  -s '$param' -t elem -n "param-name" -v "allow-unauthenticated-solr-endpoint" \
  -s '$param' -t elem -n "param-value" -v "true" \
  ${catAlfWConf}

[[ -f ${catAlfLog} ]] && {

  cp ${catAlfLog} tomcat/webapps/alfresco/WEB-INF/classes/log4j2.properties

}

### edu-sharing ########################################################################################################

my_origin="${my_prot_external}://${my_host_external}"
[[ $my_port_external != "80" && $my_port_external != "443" ]] && {
  my_origin="${my_origin}:${my_port_external}"
}

# edit a private copy and move it into place at the end (see below)
homePropTmp="$(mktemp "${homeProp}.XXXXXX")"
cp -p "${homeProp}" "${homePropTmp}"

xmlstarlet ed -L \
  -u '/properties/entry[@key="appid"]' -v "${my_home_appid}" \
  -u '/properties/entry[@key="authenticationwebservice"]' -v "${my_auth_external}" \
  -u '/properties/entry[@key="clientport"]' -v "${my_port_external}" \
  -u '/properties/entry[@key="clientprotocol"]' -v "${my_prot_external}" \
  -u '/properties/entry[@key="domain"]' -v "${my_host_external}" \
  -u '/properties/entry[@key="host"]' -v "${my_host_internal}" \
  -u '/properties/entry[@key="password"]' -v "${my_admin_pass}" \
  -u '/properties/entry[@key="port"]' -v "${my_port_internal}" \
  -u '/properties/entry[@key="allow_origin"]' -v "${my_origin},http://localhost:54361${my_allow_origin}" \
  ${homePropTmp}

xmlstarlet ed -L \
  -d '/properties/entry[@key="cookie_attributes"]' \
  ${homePropTmp}

[[ -n "${my_home_cookie_attr}" ]] && {
  xmlstarlet ed -L \
    -s '/properties' -t elem -n "entry" -v "${my_home_cookie_attr}" \
    --var entry '$prev' \
    -i '$entry' -t attr -n "key" -v "cookie_attributes" \
    ${homePropTmp}
}

# custom_html_headers of the home application is gone, the value lives in lightbend
# angular.customHtmlHeaders now - drop a leftover entry of an older image
xmlstarlet ed -L \
  -d '/properties/entry[@key="custom_html_headers"]' \
  ${homePropTmp}

[[ -n "${my_home_auth}" ]] && {

  if [[ "${my_home_auth_external}" == "true" ]]; then
    xmlstarlet ed -L \
      -s '/config/values' -t elem -n 'loginUrl' -v '' \
      -d '/config/values/loginUrl[position() != 1]' \
      -u '/config/values/loginUrl' -v "${my_home_auth_external_login}" \
      -s '/config/values' -t elem -n 'loginProvidersUrl' -v '' \
      -d '/config/values/loginProvidersUrl[position() != 1]' \
      -u '/config/values/loginProvidersUrl' -v "${my_home_auth_external_login_providers_url}" \
      -s '/config/values' -t elem -n 'loginProviderTargetUrl' -v '' \
      -d '/config/values/loginProviderTargetUrl[position() != 1]' \
      -u '/config/values/loginProviderTargetUrl' -v "${my_home_auth_external_login_provider_target_url}" \
      -s '/config/values' -t elem -n 'logout' -v '' \
      -d '/config/values/logout[position() != 1]' \
      -s '/config/values/logout' -t elem -n 'url' -v '' \
      -d '/config/values/logout/url[position() != 1]' \
      -u '/config/values/logout/url' -v "${my_home_auth_external_logout}" \
      -s '/config/values/logout' -t elem -n 'destroySession' -v '' \
      -d '/config/values/logout/destroySession[position() != 1]' \
      -u '/config/values/logout/destroySession' -v "${my_home_auth_external_logout_destroy_session}" \
      ${eduCConf}

    if [[ "${my_home_auth_external_logout_redirect}" == "true" ]]; then
      xmlstarlet ed -L \
        -s '/config/values/logout' -t elem -n 'ajax' -v '' \
        -d '/config/values/logout/ajax[position() != 1]' \
        -u '/config/values/logout/ajax' -v 'true' \
        -s '/config/values/logout' -t elem -n 'next' -v '' \
        -d '/config/values/logout/next[position() != 1]' \
        -u '/config/values/logout/next' -v "${my_home_auth_external_logout_redirect_url}" \
        ${eduCConf}
    fi
  else
    xmlstarlet ed -L \
      -s '/config/values' -t elem -n 'loginUrl' -v '' \
      -d '/config/values/loginUrl[position() != 1]' \
      -u '/config/values/loginUrl' -v "${my_path_external}/shibboleth" \
      -s '/config/values' -t elem -n 'logout' -v '' \
      -d '/config/values/logout[position() != 1]' \
      -s '/config/values/logout' -t elem -n 'url' -v '' \
      -d '/config/values/logout/url[position() != 1]' \
      -u '/config/values/logout/url' -v "${my_path_external}/logout" \
      -s '/config/values/logout' -t elem -n 'destroySession' -v '' \
      -d '/config/values/logout/destroySession[position() != 1]' \
      -u '/config/values/logout/destroySession' -v 'false' \
      ${eduCConf}
  fi
}

xmlstarlet ed -L \
  -d '/properties/entry[@key="remote_provider"]' \
  ${homePropTmp}

[[ -n "${my_home_provider}" ]] && {
  xmlstarlet ed -L \
    -s '/properties' -t elem -n "entry" -v "${my_home_provider}" \
    --var entry '$prev' \
    -i '$entry' -t attr -n "key" -v "remote_provider" \
    ${homePropTmp}
}

xmlstarlet ed -L \
  -d '/properties/entry[@key="url_dynamic"]' \
  ${homePropTmp}

[[ -n "${my_home_url_dynamic}" ]] && {
	xmlstarlet ed -L \
		-s '/properties' -t elem -n "entry" -v "${my_home_url_dynamic}" \
		--var entry '$prev' \
		-i '$entry' -t attr -n "key" -v "url_dynamic" \
		${homePropTmp}
}

# atomic replace: all pods share config/cluster, concurrent in-place writes corrupt the file
mv -f "${homePropTmp}" "${homeProp}"

# edit a private copy and move it into place at the end (see below)
eduSConfTmp="$(mktemp "${eduSConf}.XXXXXX")"
cp -p "${eduSConf}" "${eduSConfTmp}"
oauth2_begin="# BEGIN managed by entrypoint: oauth2 clients"
oauth2_end="# END managed by entrypoint: oauth2 clients"
# Removes the block written by write_oauth2_clients_block from the given config file.
remove_oauth2_clients_block() {
  local conf="$1"
  # Legacy repair: "hocon set" rewrites the file without a trailing newline, so an earlier start may have appended the
  # begin marker glued to the last config line. Move such a marker onto its own line (config text stays untouched),
  # otherwise the anchored range delete below would miss the old block and a duplicate client would be appended.
  sed -i "s/^\(.*[^[:space:]]\)[[:space:]]*${oauth2_begin}\$/\1\n${oauth2_begin}/" "${conf}"
  sed -i "/^${oauth2_begin}\$/,/^${oauth2_end}\$/d" "${conf}"
}
remove_oauth2_clients_block "${eduSConfTmp}"

if [[ -n ${my_reverse_proxy} ]]; then
  if [[ ${my_reverse_proxy} == "nginx" ]]; then
    hocon -f ${eduSConfTmp} set "repository.request.proxyHeader.ip" 'x-real-ip'
    hocon -f ${eduSConfTmp} set "repository.request.proxyHeader.host" 'x-forwarded-host'
  elif [[ ${my_reverse_proxy} == "apache2" ]]; then
    hocon -f ${eduSConfTmp} set "repository.request.proxyHeader.ip" 'X-Forwarded-For'
    hocon -f ${eduSConfTmp} set "repository.request.proxyHeader.host" 'X-Forwarded-Host'
  else
    [[ $(hocon -f ${eduSConfTmp} get "repository.request.proxyHeader.ip" 2>/dev/null) ]] && {
      hocon -f ${eduSConfTmp} unset "repository.request.proxyHeader.ip"
    }
    [[ $(hocon -f ${eduSConfTmp} get "repository.request.proxyHeader.host" 2>/dev/null) ]] && {
      hocon -f ${eduSConfTmp} unset "repository.request.proxyHeader.host"
    }
  fi
else
  [[ $(hocon -f ${eduSConfTmp} get "repository.request.proxyHeader.ip" 2>/dev/null) ]] && {
    hocon -f ${eduSConfTmp} unset "repository.request.proxyHeader.ip"
  }
  [[ $(hocon -f ${eduSConfTmp} get "repository.request.proxyHeader.host" 2>/dev/null) ]] && {
    hocon -f ${eduSConfTmp} unset "repository.request.proxyHeader.host"
  }
fi

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.from" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.from"
}
# html snippet for the head of every page - a triple quoted string, so quotes and
# line breaks of the html survive
if [[ -n "${my_home_custom_html_headers}" ]] ; then
  hocon -f ${eduSConf} set "angular.customHtmlHeaders" '"""'"${my_home_custom_html_headers}"'"""'
else
  [[ $(hocon -f ${eduSConf} get "angular.customHtmlHeaders" 2>/dev/null) ]] && {
    hocon -f ${eduSConf} unset "angular.customHtmlHeaders"
  }
fi

[[ -n "${my_mail_from}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.from" '"'"${my_mail_from}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.addReplyTo" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.addReplyTo"
}
[[ -n "${my_mail_addreplyto}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.addReplyTo" '"'"${my_mail_addreplyto}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.register.receiver" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.register.receiver"
}
[[ -n "${my_mail_register_receiver}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.register.receiver" '"'"${my_mail_register_receiver}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.report.receivers" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.report.receivers"
}
[[ -n "${my_mail_report_receiver}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.report.receivers" "[\"${my_mail_report_receiver//,/\",\"}\"]"
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.server.smtp.host" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.server.smtp.host"
}
[[ -n "${my_mail_server_smtp_host}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.server.smtp.host" '"'"${my_mail_server_smtp_host}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.server.smtp.port" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.server.smtp.port"
}
[[ -n "${my_mail_server_smtp_port}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.server.smtp.port" '"'"${my_mail_server_smtp_port}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.server.smtp.username" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.server.smtp.username"
}
[[ -n "${my_mail_server_smtp_username}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.server.smtp.username" '"'"${my_mail_server_smtp_username}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.server.smtp.password" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.server.smtp.password"
}
[[ -n "${my_mail_server_smtp_password}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.server.smtp.password" '"'"${my_mail_server_smtp_password}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.mail.server.smtp.authtype" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.mail.server.smtp.authtype"
}
[[ -n "${my_mail_server_smtp_authtype}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.mail.server.smtp.authtype" '"'"${my_mail_server_smtp_authtype}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.disableSNI4Hosts" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.disableSNI4Hosts"
}
[[ -n "${my_http_client_disablesni4hosts}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.disableSNI4Hosts" '"'"${my_http_client_disablesni4hosts}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.proxy.host" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.proxy.host"
}
[[ -n "${my_http_client_proxy_host}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.proxy.host" '"'"${my_http_client_proxy_host}"'"'
}

[[ -n "${my_http_client_proxy_nonproxyhosts}" ]] && {
  export CATALINA_OPTS="-Dhttp.nonProxyHosts=\"${my_http_client_proxy_nonproxyhosts//,/|}\" $CATALINA_OPTS"
  export CATALINA_OPTS="-Dhttps.nonProxyHosts=\"${my_http_client_proxy_nonproxyhosts//,/|}\" $CATALINA_OPTS"
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.proxy.nonproxyhosts" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.proxy.nonproxyhosts"
}
[[ -n "${my_http_client_proxy_nonproxyhosts}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.proxy.nonproxyhosts" '"'"${my_http_client_proxy_nonproxyhosts}"'"'
}

[[ -n "${my_http_client_proxy_proxyhost}" ]] && {
  export CATALINA_OPTS="-Dhttp.proxyHost=${my_http_client_proxy_proxyhost} $CATALINA_OPTS"
  export CATALINA_OPTS="-Dhttps.proxyHost=${my_http_client_proxy_proxyhost} $CATALINA_OPTS"
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.proxy.proxyhost" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.proxy.proxyhost"
}
[[ -n "${my_http_client_proxy_proxyhost}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.proxy.proxyhost" '"'"${my_http_client_proxy_proxyhost}"'"'
}

[[ -n "${my_http_client_proxy_proxypass}" ]] && {
  export CATALINA_OPTS="-Dhttp.proxyPass=${my_http_client_proxy_proxypass} $CATALINA_OPTS"
  export CATALINA_OPTS="-Dhttps.proxyPass=${my_http_client_proxy_proxypass} $CATALINA_OPTS"
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.proxy.proxypass" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.proxy.proxypass"
}
[[ -n "${my_http_client_proxy_proxypass}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.proxy.proxypass" '"'"${my_http_client_proxy_proxypass}"'"'
}

[[ -n "${my_http_client_proxy_proxyport}" ]] && {
  export CATALINA_OPTS="-Dhttp.proxyPort=${my_http_client_proxy_proxyport} $CATALINA_OPTS"
  export CATALINA_OPTS="-Dhttps.proxyPort=${my_http_client_proxy_proxyport} $CATALINA_OPTS"
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.proxy.proxyport" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.proxy.proxyport"
}
[[ -n "${my_http_client_proxy_proxyport}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.proxy.proxyport" '"'"${my_http_client_proxy_proxyport}"'"'
}

[[ -n "${my_http_client_proxy_proxyuser}" ]] && {
  export CATALINA_OPTS="-Dhttp.proxyUser=${my_http_client_proxy_proxyuser} $CATALINA_OPTS"
  export CATALINA_OPTS="-Dhttps.proxyUser=${my_http_client_proxy_proxyuser} $CATALINA_OPTS"
}

[[ $(hocon -f ${eduSConfTmp} get "repository.httpclient.proxy.proxyuser" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "repository.httpclient.proxy.proxyuser"
}
[[ -n "${my_http_client_proxy_proxyuser}" ]] && {
  hocon -f ${eduSConfTmp} set "repository.httpclient.proxy.proxyuser" '"'"${my_http_client_proxy_proxyuser}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.default-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.default-src"
}
[[ -n "${my_http_server_csp_default}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.default-src" '"'"${my_http_server_csp_default}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.connect-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.connect-src"
}
[[ -n "${my_http_server_csp_connect}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.connect-src" '"'"${my_http_server_csp_connect}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.img-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.img-src"
}
[[ -n "${my_http_server_csp_img}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.img-src" '"'"${my_http_server_csp_img}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.script-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.script-src"
}
[[ -n "${my_http_server_csp_script}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.script-src" '"'"${my_http_server_csp_script}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.font-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.font-src"
}
[[ -n "${my_http_server_csp_font}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.font-src" '"'"${my_http_server_csp_font}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.frame-ancestors" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.frame-ancestors"
}
[[ -n "${my_http_server_csp_frame}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.frame-ancestors" '"'"${my_http_server_csp_frame}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.frame-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.frame-src"
}
[[ -n "${my_http_server_csp_framesrc}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.frame-src" '"'"${my_http_server_csp_framesrc}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.media-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.media-src"
}
[[ -n "${my_http_server_csp_media}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.media-src" '"'"${my_http_server_csp_media}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.object-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.object-src"
}
[[ -n "${my_http_server_csp_object}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.object-src" '"'"${my_http_server_csp_object}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "angular.headers.Content-Security-Policy.style-src" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "angular.headers.Content-Security-Policy.style-src"
}
[[ -n "${my_http_server_csp_style}" ]] && {
  hocon -f ${eduSConfTmp} set "angular.headers.Content-Security-Policy.style-src" '"'"${my_http_server_csp_style}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "jobs.primaryHostname" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "jobs.primaryHostname"
}
[[ -n "${my_jobs_primary_hostname}" ]] && {
  hocon -f ${eduSConfTmp} set "jobs.primaryHostname" '"'"${my_jobs_primary_hostname}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "security.authentication.oauth2.enabled" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "security.authentication.oauth2.enabled"
}
[[ -n "${my_oauth2_enabled}" ]] && {
  hocon -f ${eduSConfTmp} set "security.authentication.oauth2.enabled" "${my_oauth2_enabled}"
}

[[ $(hocon -f ${eduSConfTmp} get "security.authentication.oauth2.replayStore" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "security.authentication.oauth2.replayStore"
}
[[ -n "${my_oauth2_replay_store}" ]] && {
  hocon -f ${eduSConfTmp} set "security.authentication.oauth2.replayStore" '"'"${my_oauth2_replay_store}"'"'
}

[[ $(hocon -f ${eduSConfTmp} get "security.authentication.oauth2.publicClientRefreshTokenMaxAge" 2>/dev/null) ]] && {
  hocon -f ${eduSConfTmp} unset "security.authentication.oauth2.publicClientRefreshTokenMaxAge"
}
[[ -n "${my_oauth2_public_client_refresh_token_max_age}" ]] && {
  hocon -f ${eduSConfTmp} set "security.authentication.oauth2.publicClientRefreshTokenMaxAge" '"'"${my_oauth2_public_client_refresh_token_max_age}"'"'
}

# The hocon cli has no append (+=) support, so the clients live in a marked block at the end of the file: it is removed
# right after the copy above (before any hocon command) and written again here, so the clients never accumulate and
# removing a variable removes its client. Only this block is managed, the rest of the file is untouched. "+=" adds the
# clients to those of the other (Lightbend) config files.
# Every variable REPOSITORY_SERVICE_OAUTH2_CLIENT_<NAME> (<NAME> = [A-Z0-9_]+, only a key) holds exactly one client as
# a JSON object with a non-empty string "clientId". The variables are additive, so several sources (e.g. compose
# fragments of different services) can each add their own client. Clients are written in alphabetical order of the
# variable name. Empty variables are ignored. Aborts (exit 1) on invalid json, a value that is not an object, a missing
# clientId or a clientId that occurs in more than one variable.
write_oauth2_clients_block() {
  local conf="$1" var value client client_id
  local -A seen_ids=()
  local lines=()
  while IFS= read -r var; do
    [[ -n "${var}" ]] || continue
    value="${!var:-}"
    [[ -n "${value}" ]] || continue
    # one compact "+=" line per client
    client="$(printf '%s' "${value}" | jq -ce 'if type == "object" and (.clientId | type) == "string" and (.clientId | length) > 0 then . else error("invalid") end' 2>/dev/null)" || {
      echo "${var} must be a JSON object with a non-empty string clientId" >&2
      exit 1
    }
    client_id="$(printf '%s' "${client}" | jq -r '.clientId')"
    if [[ -n "${seen_ids[${client_id}]:-}" ]]; then
      echo "clientId '${client_id}' is defined in both ${seen_ids[${client_id}]} and ${var}" >&2
      exit 1
    fi
    seen_ids["${client_id}"]="${var}"
    lines+=("security.authentication.oauth2.clients += ${client}")
  done < <(compgen -e | grep -E '^REPOSITORY_SERVICE_OAUTH2_CLIENT_[A-Z0-9_]+$' | LC_ALL=C sort)
  local -A seen_cimd_ids=()
  while IFS= read -r var; do
    [[ -n "${var}" ]] || continue
    value="${!var:-}"
    [[ -n "${value}" ]] || continue
    client="$(printf '%s' "${value}" | jq -ce 'if type == "object" and (.clientId | type) == "string" and (.clientId | length) > 0 then . else error("invalid") end' 2>/dev/null)" || {
      echo "${var} must be a JSON object with a non-empty string clientId" >&2
      exit 1
    }
    client_id="$(printf '%s' "${client}" | jq -r '.clientId')"
    if [[ -n "${seen_cimd_ids[${client_id}]:-}" ]]; then
      echo "clientId '${client_id}' is defined in both ${seen_cimd_ids[${client_id}]} and ${var}" >&2
      exit 1
    fi
    seen_cimd_ids["${client_id}"]="${var}"
    lines+=("security.authentication.oauth2.clientIdMetadataDocuments.entries += ${client}")
  done < <(compgen -e | grep -E '^REPOSITORY_SERVICE_OAUTH2_CIMD_[A-Z0-9_]+$' | LC_ALL=C sort)
  [[ ${#lines[@]} -gt 0 ]] || return 0
  # "hocon set" leaves no trailing newline; without this the begin marker would be glued to the last config line
  [[ -s "${conf}" && -n "$(tail -c1 "${conf}")" ]] && echo >> "${conf}"
  {
    echo "${oauth2_begin}"
    printf '%s\n' "${lines[@]}"
    echo "${oauth2_end}"
  } >> "${conf}"
}
write_oauth2_clients_block "${eduSConfTmp}"

# clean up empty lines in config after hocon commands
sed -i '/^[[:space:]]*$/d' ${eduSConfTmp}

# atomic replace: all pods share config/cluster, concurrent in-place writes corrupt the file
mv -f "${eduSConfTmp}" "${eduSConf}"

xmlstarlet ed -L \
  -N x="http://java.sun.com/xml/ns/javaee" \
  -u '/x:web-app/x:session-config/x:session-timeout' -v "${my_http_server_session_timeout}" \
  ${catEduWConf}

########################################################################################################################

# PLUGIN
for entrypoint in bin/plugins/plugin-*/entrypoint.sh; do
  [[ -f $entrypoint ]] && {
    source "$entrypoint" || exit 1
  }
done

########################################################################################################################

#exec /opt/bitnami/scripts/tomcat/entrypoint.sh "$@"
exec "$@"