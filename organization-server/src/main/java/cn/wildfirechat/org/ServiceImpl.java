package cn.wildfirechat.org;


import cn.wildfirechat.org.exception.IMServerException;
import cn.wildfirechat.org.exception.OrganizationDataCorruptionException;
import cn.wildfirechat.org.exception.OrganizationNoExistException;
import cn.wildfirechat.org.im.jpa.UserSessionEntity;
import cn.wildfirechat.org.im.jpa.UserSessionRepository;
import cn.wildfirechat.org.jpa.*;
import cn.wildfirechat.org.secondary.jpa.UserPassword;
import cn.wildfirechat.org.secondary.jpa.UserPasswordRepository;
import cn.wildfirechat.org.tools.ImTimestamp;
import cn.wildfirechat.org.model.EmployeeModel;
import cn.wildfirechat.org.model.OrganizationTree;
import cn.wildfirechat.org.pojo.*;
import cn.wildfirechat.org.shiro.AuthCodeToken;
import cn.wildfirechat.org.scope.ReadScope;
import cn.wildfirechat.org.scope.ScopeService;
import cn.wildfirechat.org.scope.ScopeContext;
import cn.wildfirechat.org.exception.ScopeDeniedException;
import cn.wildfirechat.org.tools.RateLimiter;
import cn.wildfirechat.common.ErrorCode;
import cn.wildfirechat.pojos.*;
import cn.wildfirechat.proto.ProtoConstants;
import cn.wildfirechat.sdk.*;
import cn.wildfirechat.sdk.model.IMResult;
import com.aliyun.oss.ClientException;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.PutObjectRequest;
import com.google.gson.Gson;
import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.auth.COSCredentials;
import com.qcloud.cos.exception.CosClientException;
import com.qcloud.cos.http.HttpProtocol;
import com.qiniu.common.QiniuException;
import com.qiniu.http.Response;
import com.qiniu.storage.Configuration;
import com.qiniu.storage.Region;
import com.qiniu.storage.UploadManager;
import com.qiniu.storage.model.DefaultPutRet;
import com.qiniu.util.Auth;
import com.qiniu.util.StringUtils;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.errors.MinioException;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authc.*;
import org.apache.shiro.subject.Subject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.web.multipart.MultipartFile;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.servlet.http.HttpServletResponse;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.time.ZoneId;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.wildfirechat.org.RestResult.RestCode.*;

@org.springframework.stereotype.Service
public class ServiceImpl implements Service {
    private static final Logger LOG = LoggerFactory.getLogger(ServiceImpl.class);

    //允许上传的图片扩展名，不包含 svg（svg 里可以嵌脚本）
    private static final Set<String> IMAGE_SUFFIXES = new HashSet<>(Arrays.asList(".jpg", ".jpeg", ".png", ".gif", ".webp"));

    //data.sql 里预置的管理员默认密码，启动时检查是否还在使用
    private static final String DEFAULT_ADMIN_PASSWORD = "admin123";

    //组织架构导入文件大小上限：20MB
    private static final long MAX_IMPORT_FILE_SIZE = 20L * 1024 * 1024;

    @Value("${im.admin_id}")
    private String mAdminId;

    @Value("${im.admin_url}")
    private String mAdminUrl;

    @Value("${im.admin_secret}")
    private String mAdminSecret;

    @Value("${media.server.media_type}")
    private int ossType;

    @Value("${media.server_url}")
    private String ossUrl;

    @Value("${media.access_key}")
    private String ossAccessKey;

    @Value("${media.secret_key}")
    private String ossSecretKey;

    @Value("${media.bucket_name}")
    private String ossBucket;
    @Value("${media.bucket_domain}")
    private String ossBucketDomain;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrganizationEntityRepository organizationEntityRepository;

    @Autowired
    private EmployeeEntityRepository employeeEntityRepository;

    @Autowired
    private RelationshipEntityRepository relationshipEntityRepository;

    @Autowired
    private ExecutiveRepository executiveRepository;

    @Autowired
    private OperationLogEntityRepository operationLogEntityRepository;

    @Autowired(required = false)
    private UserPasswordRepository userPasswordRepository;

    /**
     * 野火 IM 服务自身库的数据源。未配置 spring.im-datasource.hikari.jdbc-url 时为 null，
     * 此时「今日使用情况」返回“服务器配置错误”，其余功能不受影响。
     */
    @Autowired(required = false)
    private UserSessionRepository userSessionRepository;

    /** 判定「今日」所用的时区，为空则用 JVM 默认时区 */
    @Value("${im.usage.timezone:}")
    private String imUsageTimezone;

    /** 是否把员工手机号同步到 IM 用户资料；false 时手机号只保存在组织库，不写入 IM。 */
    @Value("${organization.sync_user_mobile:true}")
    private boolean syncUserMobile;

    /**
     * IM 库 t_user_session._dt 的时间单位：auto（默认，按数据量级自动探测）/
     * seconds / millis / micros。表数据量很大且不想每次探测 max(_dt) 时可显式指定。
     */
    @Value("${im.session.timestamp-unit:auto}")
    private String imTimestampUnit;

    /** 查 IM 库时 _uid 的 IN 分片大小 */
    private static final int IM_UID_BATCH_SIZE = 500;

    /** 「今日使用情况」导出 CSV 的表头 */
    private static final String USAGE_CSV_HEADER = "状态,姓名,用户ID,部门名称,手机号";

    @Autowired
    private ImportJobRepository importJobRepository;

    @Autowired
    private cn.wildfirechat.org.scope.ScopeService scopeService;
    @Autowired
    private cn.wildfirechat.org.config.SystemConfigService systemConfigService;
    @Autowired
    private cn.wildfirechat.org.assembler.EmployeeViewAssembler employeeViewAssembler;
    @Autowired
    private cn.wildfirechat.org.jpa.EmploymentRepository employmentRepository;
    @Autowired
    private cn.wildfirechat.org.jpa.EmploymentDeptRepository employmentDeptRepository;
    @Autowired
    private cn.wildfirechat.org.employee.EmployeeDomainService employeeDomainService;
    @Autowired
    private cn.wildfirechat.org.jpa.AdminScopeRepository adminScopeRepository;
    @Autowired
    private cn.wildfirechat.org.jpa.ImportJobErrorRepository importJobErrorRepository;
    @Autowired
    private cn.wildfirechat.org.importer.ImportPrecheck importPrecheck;
    @Autowired
    private cn.wildfirechat.org.importer.ImportExecutor importPlanExecutor;
    @Autowired
    private cn.wildfirechat.org.tree.OrganizationTreeCache organizationTreeCache;

    private RateLimiter rateLimiter;

    private final ExecutorService importExecutor = Executors.newSingleThreadExecutor();

    @PostConstruct
    private void init() {
        AdminConfig.initAdmin(mAdminUrl, mAdminSecret);
        rateLimiter = new RateLimiter(60, 200);
        markInterruptedImportJobsAsFailed();
    }

    //默认密码写在文档里是公开的，没改等于管理后台没有密码，启动时检查并告警
    @EventListener(ApplicationReadyEvent.class)
    public void checkDefaultPassword() {
        userRepository.findAll().forEach(user -> {
            String md5 = new Base64().encodeToString(DigestUtils.getDigest("MD5").digest((DEFAULT_ADMIN_PASSWORD + user.getSalt()).getBytes(StandardCharsets.UTF_8)));
            if (md5.equals(user.getPasswordMd5())) {
                LOG.warn("*****************************************************************");
                LOG.warn("账户 {} 仍在使用默认密码，请立即登录管理后台修改密码！", user.getAccount());
                LOG.warn("*****************************************************************");
            }
        });
    }

    private void markInterruptedImportJobsAsFailed() {
        try {
            Iterable<ImportJobEntity> allJobs = importJobRepository.findAll();
            long now = System.currentTimeMillis();
            for (ImportJobEntity entity : allJobs) {
                if (ImportJob.STATUS_PROCESSING.equals(entity.status)) {
                    entity.status = ImportJob.STATUS_FAILED;
                    entity.errorMessage = "服务重启，导入中断";
                    entity.updateDt = now;
                    importJobRepository.save(entity);
                    LOG.info("Marked interrupted import job {} as FAILED", entity.jobId);
                }
            }
        } catch (Exception e) {
            LOG.error("Failed to mark interrupted import jobs as failed: {}", e.getMessage(), e);
        }
    }

    @PreDestroy
    private void destroy() {
        importExecutor.shutdown();
        try {
            if (!importExecutor.awaitTermination(60, TimeUnit.SECONDS)) {
                importExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            importExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public RestResult login(HttpServletResponse httpResponse, String account, String password) {
        LOG.info("Service: login, account: {}", account);
        Subject subject = SecurityUtils.getSubject();
        UsernamePasswordToken token = new UsernamePasswordToken(account, password);

        try {
            subject.login(token);
        } catch (UnknownAccountException uae) {
            LOG.warn("Login failed - unknown account: {}", account);
            return RestResult.error(ERROR_CODE_ACCOUNT_NOT_EXIST);
        } catch (IncorrectCredentialsException ice) {
            LOG.warn("Login failed - incorrect credentials: {}", account);
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        } catch (LockedAccountException lae) {
            LOG.warn("Login failed - locked account: {}", account);
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        } catch (ExcessiveAttemptsException eae) {
            LOG.warn("Login failed - excessive attempts: {}", account);
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        } catch (AuthenticationException ae) {
            LOG.warn("Login failed - authentication error: {}", account);
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        }

        if (subject.isAuthenticated()) {
            long timeout = subject.getSession().getTimeout();
            LOG.info("Login success, account: {}, timeout: {}", account, timeout);
        } else {
            token.clear();
            LOG.warn("Login failed - not authenticated: {}", account);
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        }

        Object sessionId = subject.getSession().getId();
        httpResponse.setHeader("authToken", sessionId.toString());

        return RestResult.ok(null);
    }


    @Override
    public RestResult clientLogin(HttpServletResponse httpResponse, String authcode) {
        LOG.info("Service: clientLogin");
        Subject subject = SecurityUtils.getSubject();
        AuthCodeToken token = new AuthCodeToken(authcode);

        try {
            subject.login(token);
        } catch (UnknownAccountException uae) {
            LOG.warn("Client login failed - unknown account");
            return RestResult.error(ERROR_CODE_ACCOUNT_NOT_EXIST);
        } catch (IncorrectCredentialsException ice) {
            LOG.warn("Client login failed - incorrect credentials");
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        } catch (LockedAccountException lae) {
            LOG.warn("Client login failed - locked account");
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        } catch (ExcessiveAttemptsException eae) {
            LOG.warn("Client login failed - excessive attempts");
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        } catch (AuthenticationException ae) {
            LOG.warn("Client login failed - authentication error");
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        }

        if (subject.isAuthenticated()) {
            long timeout = subject.getSession().getTimeout();
            LOG.info("Client login success, timeout: {}", timeout);
        } else {
            LOG.warn("Client login failed - not authenticated");
            return RestResult.error(RestResult.RestCode.ERROR_CODE_PASSWORD_INCORRECT);
        }

        Object sessionId = subject.getSession().getId();
        httpResponse.setHeader("authToken", sessionId.toString());

        return RestResult.ok(null);
    }

    @Override
    public RestResult updatePassword(String oldPassword, String newPassword) {
        Subject subject = SecurityUtils.getSubject();
        if (!subject.isAuthenticated()) {
            return RestResult.error(ERROR_NOT_LOGIN);
        }
        String account = (String) subject.getPrincipal();
        Optional<User> optionalUser = userRepository.findByAccount(account);
        if (!optionalUser.isPresent()) {
            return RestResult.error(ERROR_CODE_ACCOUNT_NOT_EXIST);
        }

        User user = optionalUser.get();
        String md5 = new Base64().encodeToString(DigestUtils.getDigest("MD5").digest((oldPassword + user.getSalt()).getBytes(StandardCharsets.UTF_8)));
        if (!md5.equals(user.getPasswordMd5())) {
            return RestResult.error(ERROR_CODE_PASSWORD_INCORRECT);
        }

        String newMd5 = new Base64().encodeToString(DigestUtils.getDigest("MD5").digest((newPassword + user.getSalt()).getBytes(StandardCharsets.UTF_8)));
        user.setPasswordMd5(newMd5);
        userRepository.save(user);

        return RestResult.ok(null);
    }

    public String getUserId() {
        Subject subject = SecurityUtils.getSubject();
        if (subject.isAuthenticated()) {
            return (String) subject.getPrincipal();
        }
        return null;
    }

    @Override
    public RestResult getAccount() {
        // 管理后台的账号是 t_user 里的管理员账号，不是 IM 用户：
        // 不要再用管理员ID去 IM 查询用户资料（查不到会显示成“-”），直接返回管理员ID。
        User admin = scopeService.currentAdmin();
        if (admin != null) {
            OutputApplicationUserInfo adminInfo = new OutputApplicationUserInfo();
            adminInfo.setUserId(admin.getAccount());
            adminInfo.setDisplayName(admin.getAccount());
            return RestResult.ok(adminInfo);
        }
        return RestResult.error(ERROR_NOT_EXIST);
    }

    @Override
    public RestResult uploadMedia(MultipartFile file) throws Exception {
        if(ossType == -1){
            return RestResult.error(ERROR_CODE_NOT_CONFIG_OSS);
        }
        String originalFilename = file.getOriginalFilename();
        String suffix = "";
        String prefix = UUID.randomUUID().toString();
        if (originalFilename != null && originalFilename.contains(".")) {
            suffix = originalFilename.substring(originalFilename.lastIndexOf(".")).toLowerCase(Locale.ROOT);
        }

        //限制只能上传图片。Content-Type 是客户端自己声明的，不可信，扩展名必须在白名单内：
        //一是避免 html/svg 等可执行脚本的文件存到对象存储上，二是避免文件名里的 ../ 等字符拼进对象 key
        String contentType = file.getContentType();
        if (!IMAGE_SUFFIXES.contains(suffix) || contentType == null || !contentType.startsWith("image/")) {
            return RestResult.result(ERROR_INVALID_PARAMETER, "只能上传图片文件");
        }

        String fileName = prefix + suffix;
        File localFile = File.createTempFile(prefix, suffix);

        try {
            file.transferTo(localFile);
        } catch (IOException e) {
            e.printStackTrace();
            localFile.delete();
            return RestResult.error(ERROR_SERVER_ERROR);
        }

        String bucket = ossBucket;
        String bucketDomain = ossBucketDomain;


        String url = buildMediaUrl(bucketDomain, fileName);
        if (ossType == 1) {
            //构造一个带指定 Region 对象的配置类
            Configuration cfg = new Configuration(Region.region0());
            //...其他参数参考类注释
            UploadManager uploadManager = new UploadManager(cfg);
            //...生成上传凭证，然后准备上传

            //如果是Windows情况下，格式是 D:\\qiniu\\test.png
            String localFilePath = localFile.getAbsolutePath();
            //默认不指定key的情况下，以文件内容的hash值作为文件名
            String key = fileName;
            Auth auth = Auth.create(ossAccessKey, ossSecretKey);
            String upToken = auth.uploadToken(bucket);
            try {
                Response response = uploadManager.put(localFilePath, key, upToken);
                //解析上传成功的结果
                DefaultPutRet putRet = new Gson().fromJson(response.bodyString(), DefaultPutRet.class);
                System.out.println(putRet.key);
                System.out.println(putRet.hash);
            } catch (QiniuException ex) {
                Response r = ex.response;
                System.err.println(r.toString());
                try {
                    System.err.println(r.bodyString());
                } catch (QiniuException ex2) {
                    //ignore
                }
                return RestResult.error(ERROR_SERVER_ERROR);
            }
        } else if (ossType == 2) {
            // 创建OSSClient实例。
            OSS ossClient = new OSSClientBuilder().build(ossUrl, ossAccessKey, ossSecretKey);

            // 创建PutObjectRequest对象。
            PutObjectRequest putObjectRequest = new PutObjectRequest(bucket, fileName, localFile);

            // 上传文件。
            try {
                ossClient.putObject(putObjectRequest);
            } catch (OSSException | ClientException e) {
                e.printStackTrace();
                return RestResult.error(ERROR_SERVER_ERROR);
            }
            // 关闭OSSClient。
            ossClient.shutdown();
        } else if (ossType == 3) {
            try (InputStream inputStream = new FileInputStream(localFile);
                 MinioClient minioClient = new MinioClient.Builder().endpoint(ossUrl).credentials(ossAccessKey, ossSecretKey).build();
            ) {
                minioClient.putObject(new PutObjectArgs.Builder()
                    .bucket(bucket)
                    .object(fileName)
                    .stream(inputStream, file.getSize(), 0)
                    .build());
            } catch (MinioException e) {
                System.out.println("Error occurred: " + e);
                return RestResult.error(ERROR_SERVER_ERROR);
            } catch (NoSuchAlgorithmException | IOException | InvalidKeyException e) {
                e.printStackTrace();
                return RestResult.error(ERROR_SERVER_ERROR);
            } catch (Exception e) {
                e.printStackTrace();
                return RestResult.error(ERROR_SERVER_ERROR);
            }
        } else if (ossType == 4) {
            localFile.delete();
            return RestResult.error(ERROR_SERVER_NOT_IMPLEMENT);
        } else if (ossType == 5) {
            COSCredentials cred = new BasicCOSCredentials(ossAccessKey, ossSecretKey);
            ClientConfig clientConfig = new ClientConfig();
            String[] ss = ossUrl.split("\\.");
            if (ss.length > 3) {
                if (!ss[1].equals("accelerate")) {
                    clientConfig.setRegion(new com.qcloud.cos.region.Region(ss[1]));
                } else {
                    clientConfig.setRegion(new com.qcloud.cos.region.Region("ap-shanghai"));
                    try {
                        URL u = new URL(ossUrl);
                        clientConfig.setEndPointSuffix(u.getHost());
                    } catch (MalformedURLException e) {
                        e.printStackTrace();
                        return RestResult.error(ERROR_SERVER_ERROR);
                    }
                }
            }

            clientConfig.setHttpProtocol(HttpProtocol.https);
            COSClient cosClient = new COSClient(cred, clientConfig);

            try {
                cosClient.putObject(bucket, fileName, localFile.getAbsoluteFile());
            } catch (CosClientException e) {
                e.printStackTrace();
                return RestResult.error(ERROR_SERVER_ERROR);
            } finally {
                cosClient.shutdown();
            }
        } else {
            localFile.delete();
            return RestResult.error(ERROR_CODE_NOT_CONFIG_OSS);
        }

        UploadFileResponse response = new UploadFileResponse();
        response.setUrl(url);
        localFile.delete();
        return RestResult.ok(response);
    }

    //拼接 bucketDomain 和文件名，避免重复斜杠
    private String buildMediaUrl(String bucketDomain, String fileName) {
        if (bucketDomain == null) {
            bucketDomain = "";
        }
        if (bucketDomain.endsWith("/")) {
            return bucketDomain + fileName;
        }
        return bucketDomain + "/" + fileName;
    }

    private OrganizationEntity convertOrganization(OrganizationPojo organizationPojo) {
        OrganizationEntity entity = new OrganizationEntity();
        entity.id = organizationPojo.id;
        entity.parentId = organizationPojo.parentId;
        entity.managerId = organizationPojo.managerId;
        entity.name = organizationPojo.name;
        entity.description = organizationPojo.description;
        entity.portraitUrl = organizationPojo.portraitUrl;
        entity.tel = organizationPojo.tel;
        entity.office = organizationPojo.office;
        entity.groupId = organizationPojo.groupId;
        entity.memberCount = organizationPojo.memberCount;
        entity.sort = organizationPojo.sort;
        entity.updateDt = organizationPojo.updateDt;
        entity.createDt = organizationPojo.createDt;
        entity.companyId = organizationPojo.companyId;
        entity.orgType = organizationPojo.orgType;
        entity.status = organizationPojo.status;
        return entity;
    }

    private OrganizationPojo convertOrganization(OrganizationEntity entity) {
        OrganizationPojo pojo = new OrganizationPojo();
        pojo.id = entity.id;
        pojo.parentId = entity.parentId;
        pojo.managerId = entity.managerId;
        pojo.name = entity.name;
        pojo.description = entity.description;
        pojo.portraitUrl = entity.portraitUrl;
        pojo.tel = entity.tel;
        pojo.office = entity.office;
        pojo.groupId = entity.groupId;
        pojo.memberCount = entity.memberCount;
        pojo.sort = entity.sort;
        pojo.updateDt = entity.updateDt;
        pojo.createDt = entity.createDt;
        pojo.companyId = entity.companyId;
        pojo.orgType = entity.orgType;
        pojo.status = entity.status;
        pojo.navOnly = entity.navOnly;
        return pojo;
    }

    /** 祖先导航节点：只保留基础导航字段，避免泄露人员/领导/人数/群等数据 */
    private OrganizationPojo convertNavOnlyOrganization(OrganizationEntity entity) {
        OrganizationPojo pojo = new OrganizationPojo();
        pojo.id = entity.id;
        pojo.parentId = entity.parentId;
        pojo.name = entity.name;
        pojo.sort = entity.sort;
        pojo.companyId = entity.companyId;
        pojo.orgType = entity.orgType;
        pojo.status = entity.status;
        pojo.navOnly = true;
        return pojo;
    }

    private OrganizationPojo convertOrganizationForScope(OrganizationEntity entity, ReadScope scope) {
        if (scope.canReadOrgMembers(entity.id)) {
            return convertOrganization(entity);
        }
        return convertNavOnlyOrganization(entity);
    }

    @Override
    public RestResult createOrganization(OrganizationPojo organizationPojo) throws Exception {
        LOG.info("Service: createOrganization, name: {}, parentId: {}", organizationPojo.name, organizationPojo.parentId);
        if (organizationPojo == null || StringUtils.isNullOrEmpty(organizationPojo.name)) {
            LOG.warn("Create organization failed - name is empty");
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (!StringUtils.isNullOrEmpty(organizationPojo.groupId)) {
            return RestResult.error(ERROR_CREATE_ORG_HAS_GROUP_ID);
        }
        ScopeContext scope = scopeService.requireWritableAdmin();
        OrganizationEntity parent = null;
        int companyId;
        if (organizationPojo.parentId <= 0) {
            // 只有超级管理员可以创建根公司
            User operator = scopeService.currentAdmin();
            if (operator == null || !operator.isSuperAdmin()) {
                LOG.warn("create company rejected: not super admin");
                return RestResult.error(ERROR_NO_RIGHT);
            }
            companyId = 0;
        } else {
            Optional<OrganizationEntity> parentOptional = organizationEntityRepository.findById(organizationPojo.parentId);
            if (!parentOptional.isPresent()) {
                LOG.warn("Create organization failed - parent not exist: {}", organizationPojo.parentId);
                return RestResult.error(ERROR_PARENT_NOT_EXIST);
            }
            parent = parentOptional.get();
            if (!scope.canManageOrg(parent.id)) {
                LOG.warn("create organization rejected: parent {} out of scope", parent.id);
                return RestResult.error(ERROR_NO_RIGHT);
            }
            if (parent.status != OrganizationEntity.STATUS_NORMAL) {
                return RestResult.error(ERROR_ORGANIZATION_DISABLED);
            }
            companyId = organizationTreeCache.companyOf(parent.id);
            if (companyId <= 0) {
                return RestResult.error(ERROR_PARENT_NOT_EXIST);
            }
        }

        OrganizationEntity entity = convertOrganization(organizationPojo);
        entity.id = 0;
        entity.parentId = organizationPojo.parentId;
        entity.companyId = companyId;
        entity.orgType = parent == null ? OrganizationEntity.TYPE_COMPANY : OrganizationEntity.TYPE_DEPARTMENT;
        entity.status = OrganizationEntity.STATUS_NORMAL;
        entity.createDt = System.currentTimeMillis();
        entity.updateDt = entity.createDt;
        organizationEntityRepository.save(entity);
        if (parent == null) {
            entity.companyId = entity.id;
            organizationEntityRepository.save(entity);
        }
        organizationTreeCache.invalidate();
        touchOrganizationVersion();
        LOG.info("Organization created successfully, id: {}, name: {}, companyId: {}", entity.id, entity.name, entity.companyId);

        // 部门领导必须是该部门员工：先关联再设置，关联失败则记录告警（组织已创建，避免半途回滚）
        if (!StringUtils.isNullOrEmpty(organizationPojo.managerId)) {
            if (!isDepartmentMember(organizationPojo.managerId, entity.id)) {
                EmployeePojo link = new EmployeePojo();
                link.employeeId = organizationPojo.managerId;
                link.organizationId = entity.id;
                RestResult linkResult = employeeDomainService.create(link);
                if (linkResult.getCode() != SUCCESS.code) {
                    LOG.warn("create organization {} manager link failed: {}", entity.id, linkResult.getMessage());
                }
            }
            entity.managerId = organizationPojo.managerId;
            organizationEntityRepository.save(entity);
        }

        OrganizationId result = new OrganizationId();
        result.organizationId = entity.id;
        return RestResult.ok(result);
    }

    @Override
    public RestResult updateOrganization(OrganizationPojo organizationPojo) throws Exception {
        LOG.info("Service: updateOrganization, id: {}, name: {}", organizationPojo.id, organizationPojo.name);
        if (organizationPojo.id <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(organizationPojo.id);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ScopeContext scope = scopeService.requireWritableAdmin();
        if (!scope.canManageOrg(organizationPojo.id)) {
            LOG.warn("update organization rejected: {} out of scope", organizationPojo.id);
            return RestResult.error(ERROR_NO_RIGHT);
        }
        OrganizationEntity existing = optional.get();
        if (existing.parentId != organizationPojo.parentId) {
            return RestResult.error(ERROR_CANNOT_MODIFY_OGR_PARENT);
        }
        if (existing.groupId == null) {
            if (organizationPojo.groupId != null) {
                return RestResult.error(ERROR_UPDATE_ORG_ADD_GROUP);
            }
        } else if (!existing.groupId.equals(organizationPojo.groupId)) {
            return RestResult.error(ERROR_UPDATE_ORG_ADD_GROUP);
        }

        OrganizationEntity entity = convertOrganization(organizationPojo);
        entity.parentId = existing.parentId;
        entity.companyId = existing.companyId;
        entity.orgType = existing.orgType;
        if (entity.status != OrganizationEntity.STATUS_NORMAL && entity.status != OrganizationEntity.STATUS_DISABLED) {
            entity.status = existing.status;
        }
        entity.createDt = existing.createDt;
        entity.updateDt = System.currentTimeMillis();
        String orgManagerId = existing.managerId;
        organizationEntityRepository.save(entity);
        organizationTreeCache.invalidate();
        touchOrganizationVersion();

        // 新领导必须是该部门员工
        if (!isEqual(entity.managerId, orgManagerId) && !StringUtils.isNullOrEmpty(entity.managerId)
                && !isDepartmentMember(entity.managerId, entity.id)) {
            EmployeePojo link = new EmployeePojo();
            link.employeeId = entity.managerId;
            link.organizationId = entity.id;
            RestResult linkResult = employeeDomainService.create(link);
            if (linkResult.getCode() != SUCCESS.code) {
                return linkResult;
            }
        }

        if (!StringUtils.isNullOrEmpty(entity.groupId)) {
            if (!isEqual(entity.managerId, orgManagerId)) {
                if (StringUtils.isNullOrEmpty(entity.managerId)) {
                    // 清空部门领导时不转移群主：管理员ID不是IM用户，不能作为群主（IM 会报 not in group）；
                    // 保持原群主不变，等设置新领导时再转移。
                    LOG.warn("organization manager cleared, keep group owner unchanged, groupId: {}", entity.groupId);
                } else {
                    try {
                        GroupAdmin.transferGroup(mAdminId, entity.groupId, entity.managerId, null, null);
                    } catch (Exception e) {
                        LOG.error("Failed to transfer group owner, groupId: {}, newOwner: {}", entity.groupId, entity.managerId, e);
                        throw new IMServerException();
                    }
                }
            }
            if (!isEqual(entity.name, existing.name)) {
                try {
                    GroupAdmin.modifyGroupInfo(mAdminId, entity.groupId, ProtoConstants.ModifyGroupInfoType.Modify_Group_Name, entity.name, null, null);
                } catch (Exception e) {
                    LOG.error("Failed to modify group name, groupId: {}", entity.groupId, e);
                    throw new IMServerException();
                }
            }
            if (!isEqual(entity.portraitUrl, existing.portraitUrl)) {
                try {
                    GroupAdmin.modifyGroupInfo(mAdminId, entity.groupId, ProtoConstants.ModifyGroupInfoType.Modify_Group_Portrait, entity.portraitUrl, null, null);
                } catch (Exception e) {
                    LOG.error("Failed to modify group portrait, groupId: {}", entity.groupId, e);
                    throw new IMServerException();
                }
            }
        }
        updateOrganizationMemberCount(entity.id);
        return RestResult.ok(null);
    }

    @Override
    public RestResult setOrganizationManager(int id, String managerId) throws Exception {
        LOG.info("Service: setOrganizationManager, id: {}, managerId: {}", id, managerId);
        if (id <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ScopeContext scope = scopeService.requireWritableAdmin();
        if (!scope.canManageOrg(id)) {
            return RestResult.error(ERROR_NO_RIGHT);
        }
        OrganizationEntity entity = optional.get();
        String orgManagerId = entity.managerId;
        if (isEqual(entity.managerId, managerId)) {
            return RestResult.ok(null);
        }
        // 部门领导必须属于该部门：不是成员时先关联（受范围校验保护）
        if (!StringUtils.isNullOrEmpty(managerId) && !isDepartmentMember(managerId, id)) {
            EmployeePojo link = new EmployeePojo();
            link.employeeId = managerId;
            link.organizationId = id;
            RestResult linkResult = employeeDomainService.create(link);
            if (linkResult.getCode() != SUCCESS.code) {
                return linkResult;
            }
        }
        entity.managerId = managerId;
        entity.updateDt = System.currentTimeMillis();
        organizationEntityRepository.save(entity);
        if (!StringUtils.isNullOrEmpty(entity.groupId)) {
            if (StringUtils.isNullOrEmpty(managerId)) {
                // 清空部门领导时保持原群主，不能把管理员ID（非IM用户）设置为群主
                LOG.warn("organization manager cleared, keep group owner unchanged, groupId: {}", entity.groupId);
            } else {
                try {
                    GroupAdmin.transferGroup(mAdminId, entity.groupId, managerId, null, null);
                } catch (Exception e) {
                    LOG.error("Failed to transfer group owner, groupId: {}, newOwner: {}", entity.groupId, managerId, e);
                    throw new IMServerException();
                }
            }
        }
        updateOrganizationMemberCount(entity.id);
        touchOrganizationVersion();
        return RestResult.ok(null);
    }

    //判断2个字符串是否相等
    private boolean isEqual(String left, String right) {
        if (StringUtils.isNullOrEmpty(left)) {
            return StringUtils.isNullOrEmpty(right);
        } else {
            return left.equals(right);
        }
    }

    @Override
    public RestResult moveOrganization(int id, int newParentId) throws Exception {
        LOG.info("Service: moveOrganization, id: {}, newParentId: {}", id, newParentId);
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            //组织不存在
            LOG.warn("Move organization failed - not exist: {}", id);
            return RestResult.error(ERROR_NOT_EXIST);
        }
        OrganizationEntity entity = optional.get();
        ScopeContext moveScope = scopeService.requireWritableAdmin();
        if (!moveScope.canManageOrg(id)) {
            LOG.warn("Move organization rejected - source out of scope: {}", id);
            return RestResult.error(ERROR_NO_RIGHT);
        }
        if (newParentId > 0) {
            Optional<OrganizationEntity> newParentOptional = organizationEntityRepository.findById(newParentId);
            if (!newParentOptional.isPresent()) {
                return RestResult.error(ERROR_PARENT_NOT_EXIST);
            }
            if (!moveScope.canManageOrg(newParentId)) {
                LOG.warn("Move organization rejected - target parent out of scope: {}", newParentId);
                return RestResult.error(ERROR_NO_RIGHT);
            }
            int sourceCompany = organizationTreeCache.companyOf(id);
            int targetCompany = organizationTreeCache.companyOf(newParentId);
            if (sourceCompany != targetCompany) {
                // 跨公司移动需要同步重算整棵子树的公司归属、任职与授权，一期先禁止
                return RestResult.result(ERROR_INVALID_PARAMETER, "部门不能跨公司移动");
            }
        }

        if (entity.parentId == newParentId) {
            return RestResult.ok(null);
        }

        if (newParentId > 0) {
            optional = organizationEntityRepository.findById(newParentId);
            if (!optional.isPresent()) {
                //目标组织不存在
                LOG.warn("Move organization failed - target not exist: {}", newParentId);
                return RestResult.error(ERROR_NOT_EXIST);
            }
        }

        //获取移动前的上级组织
        List<OrganizationEntity> previousAncestors = getAncestorOrganization(id);
        //获取移动前的深度
        int oldDepth = getOrganizationDepth(id);
        //获取移动前组织下的所有关系
        List<RelationshipEntity> relationshipEntities = relationshipEntityRepository.getOrganizationRelationshipsBelowDepth(id, oldDepth);
        //删除移动前组织下的所有关系
        relationshipEntityRepository.deleteAll(relationshipEntities);

        //获取组织下的所有员工
        Set<String> employees = new HashSet<>();
        relationshipEntities.forEach(entity12 -> employees.add(entity12.employeeId));

        //把组织移动到新的父组织下
        entity.parentId = newParentId;
        entity.updateDt = System.currentTimeMillis();
        organizationEntityRepository.save(entity);

        //获取移动后的上级组织
        List<OrganizationEntity> afterAncestors = getAncestorOrganization(id);
        //获取移动后的深度
        int newDepth = getOrganizationDepth(id);
        //当前组织的所有关系加上变更
        relationshipEntities.forEach(entity1 -> {
            entity1.depth += (newDepth - oldDepth);
            entity1.updateDt = System.currentTimeMillis();
            if (afterAncestors.isEmpty()) {
                entity1.parentOrganizationId = 0;
            } else {
                entity1.parentOrganizationId = afterAncestors.get(afterAncestors.size() - 1).id;
            }
        });
        //保存当前组织的变更
        relationshipEntityRepository.saveAll(relationshipEntities);

        //获取移动前和移动后的共同节点。
        List<Integer> commonIds = new ArrayList<>();
        previousAncestors.forEach(before -> {
            for (OrganizationEntity after : afterAncestors) {
                if (after.id == before.id) {
                    commonIds.add(after.id);
                    break;
                }
            }
        });

        List<RelationshipID> changedRelationshipIds = new ArrayList<>();
        employees.forEach(s -> {
            RelationshipID relationshipEntity = new RelationshipID();
            relationshipEntity.employeeId = s;
            changedRelationshipIds.add(relationshipEntity);
        });
        //退出的组织，需要退出群组和删掉关系
        for (int i = 0; i < previousAncestors.size(); i++) {
            OrganizationEntity organizationEntity = previousAncestors.get(i);
            if (!commonIds.contains(organizationEntity.id)) {
                int depth = i;
                quitGroup(organizationEntity.groupId, employees);
                changedRelationshipIds.forEach(entity13 -> {
                    entity13.organizationId = organizationEntity.id;
                    entity13.depth = depth;
                });
                relationshipEntityRepository.deleteAllById(changedRelationshipIds);
                updateOrganizationMemberCount(organizationEntity.id);
            }
        }

        List<RelationshipEntity> changedRelationshipEntitys = new ArrayList<>();
        employees.forEach(s -> {
            RelationshipEntity relationshipEntity = new RelationshipEntity();
            relationshipEntity.employeeId = s;
            changedRelationshipEntitys.add(relationshipEntity);
        });
        //加入的新组织，需要加入群和加入关系
        int parentOrgId = 0;
        for (int i = 0; i < afterAncestors.size(); i++) {
            OrganizationEntity organizationEntity = afterAncestors.get(i);
            if (!commonIds.contains(organizationEntity.id)) {
                int depth = i;
                addGroup(organizationEntity.groupId, organizationEntity.managerId, employees);
                for (RelationshipEntity entity13 : changedRelationshipEntitys) {
                    entity13.organizationId = organizationEntity.id;
                    entity13.depth = depth;
                    entity13.parentOrganizationId = parentOrgId;
                    entity13.createDt = System.currentTimeMillis();
                    entity13.updateDt = entity13.createDt;
                }
                relationshipEntityRepository.saveAll(changedRelationshipEntitys);
                updateOrganizationMemberCount(organizationEntity.id);
            }
            parentOrgId = organizationEntity.id;
        }

        organizationTreeCache.invalidate();
        touchOrganizationVersion();
        LOG.info("Organization moved successfully, id: {}, newParentId: {}", id, newParentId);
        return RestResult.ok(null);
    }

    private void quitGroup(String groupId, Collection<String> members) throws IMServerException {
        if (members == null || members.isEmpty()) {
            return;
        }

        try {
            GroupAdmin.kickoffGroupMembers(mAdminId, groupId, new ArrayList<>(members), null, null);
            LOG.info("Quit group success, groupId: {}, members count: {}", groupId, members.size());
        } catch (Exception e) {
            LOG.error("Quit group failed, groupId: {}, error: {}", groupId, e.getMessage(), e);
            throw new IMServerException();
        }
    }

    private void addGroup(String groupId, String owner, Collection<String> members) throws IMServerException {
        if (StringUtils.isNullOrEmpty(groupId)) {
            return;
        }
        if (members == null || members.isEmpty()) {
            return;
        }

        List<PojoGroupMember> pojoGroupMembers = new ArrayList<>();
        members.forEach(s -> {
            PojoGroupMember pojoGroupMember = new PojoGroupMember();
            pojoGroupMember.setMember_id(s);
            if (s.equals(owner)) {
                pojoGroupMember.setType(ProtoConstants.GroupMemberType.GroupMemberType_Owner);
            }
            pojoGroupMembers.add(pojoGroupMember);
        });

        try {
            GroupAdmin.addGroupMembers(mAdminId, groupId, pojoGroupMembers, null, null);
            LOG.info("Add group members success, groupId: {}, members count: {}", groupId, members.size());
        } catch (Exception e) {
            LOG.error("Add group members failed, groupId: {}, error: {}", groupId, e.getMessage(), e);
            throw new IMServerException();
        }
    }

    @Override
    public RestResult queryOrganization(int id) {
        LOG.debug("Service: queryOrganization, id: {}", id);
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            LOG.warn("Query organization failed - not exist: {}", id);
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ReadScope scope = scopeService.resolveReadScope();
        if (!scope.canViewOrg(id)) {
            LOG.warn("Query organization denied - out of scope: {}", id);
            return RestResult.error(ERROR_NO_RIGHT);
        }
        return RestResult.ok(convertOrganizationForScope(optional.get(), scope));
    }

    @Override
    public RestResult queryOrganizationEx(int id) {
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ReadScope scope = scopeService.resolveReadScope();
        if (!scope.canViewOrg(id)) {
            LOG.warn("Query organization detail denied - out of scope: {}", id);
            return RestResult.error(ERROR_NO_RIGHT);
        }
        OrganizationWithChildren result = new OrganizationWithChildren();
        result.organization = convertOrganizationForScope(optional.get(), scope);
        result.subOrganizations = new ArrayList<>();
        result.employees = new ArrayList<>();
        if (result.organization.navOnly) {
            // 祖先导航节点：只返回基础导航信息，不返回人员/下级业务数据
            return RestResult.ok(result);
        }
        List<OrganizationEntity> subOrganizations = organizationEntityRepository.findAllByParentId(id);
        if (subOrganizations != null && !subOrganizations.isEmpty()) {
            List<Integer> subIds = subOrganizations.stream().map(o -> o.id).collect(Collectors.toList());
            List<Integer> hasChildrenIds = organizationEntityRepository.findParentIdsWithChildren(subIds);
            Set<Integer> hasChildrenSet = new HashSet<>(hasChildrenIds);
            for (OrganizationEntity organizationEntity : subOrganizations) {
                if (!scope.canViewOrg(organizationEntity.id)) {
                    continue;
                }
                OrganizationPojo pojo = convertOrganizationForScope(organizationEntity, scope);
                pojo.hasChildren = hasChildrenSet.contains(organizationEntity.id);
                result.subOrganizations.add(pojo);
            }
        }
        if (scope.canReadOrgMembers(id)) {
            List<EmployeeEntity> employees = employeeEntityRepository.findByOrganizationId(id);
            if (employees != null && !employees.isEmpty()) {
                int companyId = organizationTreeCache.companyOf(id);
                List<EmployeePojo> assembled = employeeViewAssembler.assemble(employees, scope,
                        companyId > 0 ? companyId : null);
                String managerId = optional.get().managerId;
                for (EmployeePojo pojo : assembled) {
                    if (pojo.employeeId != null && pojo.employeeId.equals(managerId)) {
                        result.employees.add(0, pojo);
                    } else {
                        result.employees.add(pojo);
                    }
                }
            }
        }
        return RestResult.ok(result);
    }

    @Override
    public RestResult queryListOrganization(List<Integer> ids) {
        ReadScope scope = scopeService.resolveReadScope();
        Iterable<OrganizationEntity> entities = organizationEntityRepository.findAllById(ids);
        List<OrganizationPojo> list = new ArrayList<>();
        for (OrganizationEntity organizationEntity : entities) {
            if (!scope.canViewOrg(organizationEntity.id)) {
                continue;
            }
            list.add(convertOrganizationForScope(organizationEntity, scope));
        }
        return RestResult.ok(list);
    }

    @Override
    public RestResult queryRootOrganization() {
        ReadScope scope = scopeService.resolveReadScope();
        List<OrganizationEntity> entities = organizationEntityRepository.findRootEntity();
        List<OrganizationPojo> result = new ArrayList<>();
        for (OrganizationEntity entity : entities) {
            if (!scope.canViewOrg(entity.id)) {
                continue;
            }
            OrganizationPojo pojo = convertOrganizationForScope(entity, scope);
            pojo.hasChildren = !organizationEntityRepository.findAllByParentId(entity.id).isEmpty();
            result.add(pojo);
        }
        return RestResult.ok(result);
    }

    @Override
    public RestResult searchOrganization(String keyword, int page, int count) {
        if (page < 0) {
            page = 0;
        }
        if (count <= 0) {
            count = 20;
        }
        ReadScope scope = scopeService.resolveReadScope();
        Pageable pageable = PageRequest.of(page, count);
        Page<OrganizationEntity> entityPage;
        if (scope.isAll()) {
            entityPage = organizationEntityRepository.searchEntity(keyword, pageable);
        } else {
            Set<Integer> orgIds = scope.queryOrgIds();
            if (orgIds == null || orgIds.isEmpty()) {
                PageResponse<OrganizationPojo> empty = new PageResponse<>();
                empty.totalCount = 0;
                empty.totalPages = 0;
                empty.currentPage = page;
                empty.contents = new ArrayList<>();
                return RestResult.ok(empty);
            }
            entityPage = organizationEntityRepository.searchEntityInOrganizations(keyword, orgIds, pageable);
        }
        PageResponse<OrganizationPojo> response = new PageResponse<>();
        response.totalCount = (int) entityPage.getTotalElements();
        response.totalPages = entityPage.getTotalPages();
        response.currentPage = page;
        response.contents = new ArrayList<>();
        entityPage.getContent().forEach(organizationEntity -> response.contents.add(convertOrganizationForScope(organizationEntity, scope)));
        return RestResult.ok(response);
    }

    @Override
    public RestResult organizationEmployees(int id) {
        ReadScope scope = scopeService.resolveReadScope();
        if (!scope.canReadOrgMembers(id)) {
            return RestResult.error(ERROR_NO_RIGHT);
        }
        List<String> employees = relationshipEntityRepository.getOrganizationMembers(id);
        return RestResult.ok(employees);
    }

    @Override
    public RestResult organizationBatchEmployees(List<Integer> ids) {
        ReadScope scope = scopeService.resolveReadScope();
        List<Integer> readable = new ArrayList<>();
        for (Integer id : ids) {
            if (id != null && scope.canReadOrgMembers(id)) {
                readable.add(id);
            }
        }
        if (readable.isEmpty()) {
            return RestResult.ok(new ArrayList<String>());
        }
        List<String> employees = relationshipEntityRepository.getOrganizationBatchMembers(readable);
        return RestResult.ok(employees);
    }

    /**
     * 今日使用情况：返回该部门（含所有子部门）的<b>全部成员</b>，分两组。
     * 「在线」= 今天登录过且会话仍然有效（t_user_session._deleted = 0 且 _dt >= 今日 0 点），按登录时间倒序；
     * 「未登录」= 部门内其余成员（含“今天登录过但已登出”的人），按部门、姓名排序。
     * <p>
     * 数据来源：野火 IM 库 t_user_session（只读）+ 组织库 t_employee / t_relationship / t_organization。
     * 口径依据官方《野火IM数据库表结构说明》：_dt = 最后更新/活跃时间戳（业务上当登录时间用），
     * _deleted = 0 正常 / 1 已登出或过期。
     */
    @Override
    public RestResult getTodayUsage(int organizationId, int page, int count) {
        RestResult invalid = validateUsageRequest(organizationId);
        if (invalid != null) {
            return invalid;
        }
        if (page < 0) {
            page = 0;
        }
        if (count <= 0 || count > 500) {
            count = 20;
        }

        List<TodayUsagePojo> all = buildTodayUsageList(organizationId);
        int totalCount = all.size();
        int from = Math.min(page * count, totalCount);
        int to = Math.min(from + count, totalCount);

        TodayUsageResponse response = new TodayUsageResponse();
        response.totalCount = totalCount;
        response.totalPages = (totalCount + count - 1) / count;
        response.currentPage = page;
        response.onlineCount = countOnline(all);
        response.notLoggedInCount = totalCount - response.onlineCount;
        response.contents = new ArrayList<>(all.subList(from, to));
        LOG.info("Service: getTodayUsage done, organizationId: {}, online: {}, notLoggedIn: {}",
                organizationId, response.onlineCount, response.notLoggedInCount);
        return RestResult.ok(response);
    }

    /**
     * 导出「今日使用情况」CSV：在线的用户在前、未登录的在后，覆盖部门（含子部门）全部成员。
     * <p>
     * 返回 CSV 文本而不是直接写 HTTP 响应体，是为了复用统一的登录态与错误处理
     * （例如未配 IM 数据源时能正常返回“服务器配置错误”），由前端落成文件。
     */
    @Override
    public RestResult exportTodayUsage(int organizationId) {
        RestResult invalid = validateUsageRequest(organizationId);
        if (invalid != null) {
            return invalid;
        }
        List<TodayUsagePojo> all = buildTodayUsageList(organizationId);
        LOG.info("Service: exportTodayUsage, organizationId: {}, rowCount: {}", organizationId, all.size());
        return RestResult.ok(toUsageCsv(all));
    }

    /** 两个「今日使用情况」接口共用的前置校验，返回 null 表示通过 */
    private RestResult validateUsageRequest(int organizationId) {
        if (userSessionRepository == null) {
            LOG.warn("today usage rejected - IM datasource is not configured, " +
                    "please configure spring.im-datasource.hikari.jdbc-url");
            return RestResult.error(ERROR_SERVER_CONFIG_ERROR);
        }
        if (organizationId <= 0) {
            LOG.warn("today usage rejected - invalid organizationId: {}", organizationId);
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        // 管理员：必须是可管理组织（祖先导航节点不可看使用情况）
        ScopeContext adminScope = adminScopeOrNull();
        if (adminScope != null) {
            if (!adminScope.canManageOrg(organizationId)) {
                LOG.warn("today usage rejected - organization {} out of admin scope", organizationId);
                return RestResult.error(ERROR_NO_RIGHT);
            }
            return null;
        }
        // 客户端：可见性 + 必须是该部门（含子部门）成员
        ReadScope readScope = scopeService.resolveReadScope();
        if (!readScope.canReadOrgMembers(organizationId)) {
            LOG.warn("today usage rejected - organization {} not visible to client", organizationId);
            return RestResult.error(ERROR_NO_RIGHT);
        }
        Subject subject = SecurityUtils.getSubject();
        if (!subject.isPermitted("user:admin")) {
            String uid = (String) subject.getPrincipal();
            if (uid == null || !relationshipEntityRepository.getOrganizationMembers(organizationId).contains(uid)) {
                LOG.warn("today usage rejected - user {} is not in organization {}", uid, organizationId);
                return RestResult.error(ERROR_NO_RIGHT);
            }
        }
        return null;
    }

    /**
     * 组装完整的成员列表：在线在前（按登录时间倒序），未登录在后（按部门、姓名排序）。
     * 列表与 CSV 共用这一份结果，保证界面看到的内容和导出的内容一致。
     */
    private List<TodayUsagePojo> buildTodayUsageList(int organizationId) {
        // 组织库的 t_relationship 里 organization_id 已冗余记录了所有祖先部门，
        // 所以这一次查询拿到的是整棵子树的人员
        List<String> employeeIds = relationshipEntityRepository.getOrganizationMembers(organizationId);

        // _dt 的单位官方文档没写明，先把「今日 0 点」换算成表里实际的单位，否则阈值会差 1000 倍、
        // 当天记录会被全部过滤掉
        ImTimestamp.Unit unit = sessionTimestampUnit();
        long since = ImTimestamp.fromMillis(ImTimestamp.todayStartMillis(usageZone()), unit);
        LOG.info("Service: buildTodayUsageList, organizationId: {}, memberCount: {}, dtUnit: {}, since: {}",
                organizationId, employeeIds.size(), unit, since);

        // 1) 按分片拉取今天的有效会话，为每个用户保留 _dt 最大的那一条
        //    （一个用户多台设备在 t_user_session 里就是多行，这里要合并成一行）
        Map<String, UserSessionEntity> latestByUser = new HashMap<>();
        for (List<String> batch : partition(employeeIds, IM_UID_BATCH_SIZE)) {
            for (UserSessionEntity session : userSessionRepository.findActiveSessionsSince(since, batch)) {
                if (session.getUid() == null) {
                    continue;
                }
                UserSessionEntity exist = latestByUser.get(session.getUid());
                // 同一张表里的 _dt 单位一致，直接比原始值即可
                if (exist == null || exist.getDt() < session.getDt()) {
                    latestByUser.put(session.getUid(), session);
                }
            }
        }
        List<UserSessionEntity> onlineSessions = new ArrayList<>(latestByUser.values());
        // 按登录时间倒序，即“按照最新登录顺序排列”
        onlineSessions.sort((a, b) -> Long.compare(b.getDt(), a.getDt()));

        // 2) 补组织库信息。这里必须覆盖全部成员而不是只查当前页，
        //    因为未登录的人也要出现在列表和 CSV 里
        Map<String, EmployeeEntity> employeeMap = new HashMap<>();
        for (List<String> batch : partition(employeeIds, IM_UID_BATCH_SIZE)) {
            for (EmployeeEntity employee : employeeEntityRepository.findAllById(batch)) {
                employeeMap.put(employee.employeeId, employee);
            }
        }
        Map<String, String> departmentNames = new HashMap<>();
        for (List<String> batch : partition(employeeIds, IM_UID_BATCH_SIZE)) {
            for (Object[] row : relationshipEntityRepository.getEmployeeDepartmentNames(batch)) {
                String employeeId = (String) row[0];
                String departmentName = (String) row[1];
                if (employeeId == null || departmentName == null) {
                    continue;
                }
                // 支持一人多部门，用“、”连接
                String exist = departmentNames.get(employeeId);
                departmentNames.put(employeeId, exist == null ? departmentName : exist + "、" + departmentName);
            }
        }

        // 3) 在线在前
        List<TodayUsagePojo> result = new ArrayList<>();
        Set<String> onlineIds = new HashSet<>();
        for (UserSessionEntity session : onlineSessions) {
            TodayUsagePojo pojo = buildUsagePojo(session.getUid(), employeeMap, departmentNames);
            pojo.status = TodayUsagePojo.STATUS_ONLINE;
            pojo.platform = session.getPlatform();
            pojo.ip = session.getIp();
            pojo.loginTime = ImTimestamp.toMillis(session.getDt(), unit);
            result.add(pojo);
            onlineIds.add(session.getUid());
        }

        // 4) 未登录在后，按部门、姓名排序，保证每次打开的先后顺序一致
        List<TodayUsagePojo> notLoggedIn = new ArrayList<>();
        for (String employeeId : employeeIds) {
            if (onlineIds.contains(employeeId)) {
                continue;
            }
            TodayUsagePojo pojo = buildUsagePojo(employeeId, employeeMap, departmentNames);
            pojo.status = TodayUsagePojo.STATUS_NOT_LOGGED_IN;
            notLoggedIn.add(pojo);
        }
        notLoggedIn.sort(Comparator
                .comparing((TodayUsagePojo p) -> p.departmentName == null ? "" : p.departmentName)
                .thenComparing(p -> p.name == null ? "" : p.name)
                .thenComparing(p -> p.employeeId == null ? "" : p.employeeId));
        result.addAll(notLoggedIn);
        return result;
    }

    /** 用组织库的信息填一行记录（姓名、手机号、头像、部门名称） */
    private TodayUsagePojo buildUsagePojo(String employeeId, Map<String, EmployeeEntity> employeeMap,
                                          Map<String, String> departmentNames) {
        TodayUsagePojo pojo = new TodayUsagePojo();
        pojo.employeeId = employeeId;
        pojo.departmentName = departmentNames.get(employeeId);
        EmployeeEntity employee = employeeMap.get(employeeId);
        if (employee != null) {
            pojo.name = employee.name;
            pojo.mobile = employee.mobile;
            pojo.portraitUrl = employee.portraitUrl;
        }
        return pojo;
    }

    private static int countOnline(List<TodayUsagePojo> rows) {
        int count = 0;
        for (TodayUsagePojo row : rows) {
            if (row.status == TodayUsagePojo.STATUS_ONLINE) {
                count++;
            }
        }
        return count;
    }

    /**
     * 生成 CSV 文本。开头带 UTF-8 BOM，否则 Excel 双击打开中文会乱码；
     * 换行用 \r\n 兼容 Excel。
     */
    private static String toUsageCsv(List<TodayUsagePojo> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF');
        sb.append(USAGE_CSV_HEADER).append("\r\n");
        for (TodayUsagePojo row : rows) {
            sb.append(csvField(row.status == TodayUsagePojo.STATUS_ONLINE ? "在线" : "未登录")).append(',')
                    .append(csvField(row.name)).append(',')
                    .append(csvField(row.employeeId)).append(',')
                    .append(csvField(row.departmentName)).append(',')
                    .append(csvField(row.mobile)).append("\r\n");
        }
        return sb.toString();
    }

    /** 按 RFC4180 转义：字段含逗号/引号/换行时用双引号包裹，内部引号翻倍 */
    private static String csvField(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value.replace("\"", "\"\"");
        if (escaped.contains(",") || escaped.contains("\"")
                || escaped.contains("\n") || escaped.contains("\r")) {
            return "\"" + escaped + "\"";
        }
        return escaped;
    }

    /**
     * 判定 t_user_session._dt 的时间单位。优先用配置项，
     * 未配置（auto）时取表中 max(_dt) 按数值量级推断。
     */
    private ImTimestamp.Unit sessionTimestampUnit() {
        ImTimestamp.Unit configured = ImTimestamp.parseUnit(imTimestampUnit);
        if (configured != null) {
            return configured;
        }
        Long maxDt = userSessionRepository.findMaxDt();
        ImTimestamp.Unit detected = ImTimestamp.detectUnit(maxDt == null ? 0 : maxDt);
        LOG.info("Service: auto detected _dt unit as {}, max(_dt) = {}", detected, maxDt);
        return detected;
    }

    /**
     * 判定「今日」所用的时区。配置项 im.usage.timezone 为空时用 JVM 默认时区。
     * 容器/服务器时区若是 UTC，务必显式配置，否则「今日」会偏移。
     */
    private ZoneId usageZone() {
        String configured = imUsageTimezone == null ? "" : imUsageTimezone.trim();
        if (configured.isEmpty()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(configured);
        } catch (Exception e) {
            LOG.warn("Invalid im.usage.timezone: {}, fallback to JVM default timezone", configured);
            return ZoneId.systemDefault();
        }
    }

    /** 把列表切成固定大小的批次，避免 SQL 的 IN 列表过长 */
    private static <T> List<List<T>> partition(List<T> source, int size) {
        List<List<T>> batches = new ArrayList<>();
        if (source == null || source.isEmpty()) {
            return batches;
        }
        for (int i = 0; i < source.size(); i += size) {
            batches.add(source.subList(i, Math.min(i + size, source.size())));
        }
        return batches;
    }

    @Override
    public RestResult deleteOrganization(int id) throws Exception {
        LOG.info("Service: deleteOrganization, id: {}", id);
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            LOG.warn("Delete organization failed - not exist: {}", id);
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ScopeContext scope = scopeService.requireWritableAdmin();
        if (!scope.canManageOrg(id)) {
            return RestResult.error(ERROR_NO_RIGHT);
        }
        List<OrganizationEntity> subEntities = organizationEntityRepository.findAllByParentId(id);
        if (!subEntities.isEmpty()) {
            LOG.warn("Delete organization failed - has children: {}", id);
            return RestResult.error(ERROR_OGR_CHILD_NOT_EMPTY);
        }
        List<String> members = relationshipEntityRepository.getOrganizationMembers(id);
        boolean companyNode = organizationEntityRepository.findById(id).get().parentId == 0;
        if (companyNode) {
            User operator = scopeService.currentAdmin();
            if (operator == null || !operator.isSuperAdmin()) {
                return RestResult.error(ERROR_NO_RIGHT);
            }
            if (!members.isEmpty()) {
                return RestResult.result(ERROR_ORGANIZATION_HAS_EMPLOYEES,
                        "公司「" + optional.get().name + "」下还有 " + members.size()
                                + " 名员工，不能删除；请先移出、调岗或删除员工");
            }
            if (!adminScopeRepository.findByOrganizationId(id).isEmpty()) {
                return RestResult.result(ERROR_DATA_CONFLICT, "公司仍被管理员授权引用，请先收回授权");
            }
        } else if (!members.isEmpty()) {
            // 部门里有员工：直属员工中没有本公司其它部门的会移动到上级部门；
            // 同时属于本公司其它部门的只移除本部门关系；不结束任职、不影响 IM。
            int parentDepartmentId = optional.get().parentId;
            if (parentDepartmentId <= 0) {
                return RestResult.error(ERROR_ORGANIZATION_NOT_EXIST);
            }
            for (String employeeId : new ArrayList<>(members)) {
                boolean hasSameCompanyOtherDepartment = false;
                int companyId = organizationTreeCache.companyOf(id);
                for (EmploymentDeptEntity department : employmentDeptRepository
                        .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE)) {
                    if (department.departmentId != id && department.companyId == companyId) {
                        hasSameCompanyOtherDepartment = true;
                        break;
                    }
                }
                if (!hasSameCompanyOtherDepartment && !scope.isPlatformAdmin()
                        && !scope.canManageOrg(parentDepartmentId)) {
                    return RestResult.result(ERROR_NO_RIGHT,
                            "上级部门不在您的管理范围，无法自动移动员工；请先调整员工任职或由超级管理员删除");
                }
                RestResult moved = employeeDomainService.moveToParentOnDepartmentDelete(
                        employeeId, id, parentDepartmentId);
                if (moved.getCode() != SUCCESS.code) {
                    return moved;
                }
            }
        }
        if (!StringUtils.isNullOrEmpty(optional.get().groupId)) {
            try {
                GroupAdmin.dismissGroup(mAdminId, optional.get().groupId, null, null);
            } catch (Exception e) {
                LOG.error("Dismiss group failed, groupId: {}", optional.get().groupId, e);
                throw new IMServerException();
            }
        }
        organizationEntityRepository.deleteById(id);
        cleanupDanglingRelationships();
        organizationTreeCache.invalidate();
        touchOrganizationVersion();
        LOG.info("Organization deleted successfully, id: {}", id);
        return RestResult.ok(null);
    }

    @Override
    public RestResult createOrganizationGroup(int id, String groupId) throws IMServerException {
        LOG.info("Service: createOrganizationGroup, id: {}, groupId: {}", id, groupId);
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            LOG.warn("Create organization group failed - organization not exist: {}", id);
            return RestResult.error(ERROR_NOT_EXIST);
        }
        OrganizationEntity entity = optional.get();
        scopeService.requireManageOrg(entity.id);
        if (entity.status != OrganizationEntity.STATUS_NORMAL) {
            return RestResult.error(ERROR_ORGANIZATION_DISABLED);
        }
        if (!StringUtils.isNullOrEmpty(entity.groupId)) {
            LOG.warn("Create organization group failed - already has group: {}", id);
            return RestResult.error(ERROR_ALREADY_EXIST);
        }

        if (StringUtils.isNullOrEmpty(entity.managerId)) {
            LOG.warn("Create organization group failed - no manager: {}", id);
            return RestResult.error(ERROR_ORG_CREATE_GROUP_NEED_MANAGER);
        }

        PojoGroupInfo groupInfo = new PojoGroupInfo();
        groupInfo.setOwner(entity.managerId);
        groupInfo.setName(entity.name);
        groupInfo.setPortrait(entity.portraitUrl);
        //organization group type
        groupInfo.setType(3);
        groupInfo.setMax_member_count(10000);

        List<String> members = relationshipEntityRepository.getOrganizationMembers(id);
        List<PojoGroupMember> pojoGroupMembers = new ArrayList<>();
        members.forEach(s -> {
            PojoGroupMember pojoGroupMember = new PojoGroupMember();
            pojoGroupMember.setMember_id(s);
            if (s.equals(entity.managerId)) {
                pojoGroupMember.setType(ProtoConstants.GroupMemberType.GroupMemberType_Owner);
            }
            pojoGroupMembers.add(pojoGroupMember);
        });

        try {
            IMResult<OutputCreateGroupResult> createGroupResultIMResult = GroupAdmin.createGroup(mAdminId, groupInfo, pojoGroupMembers, null, null);
            if (createGroupResultIMResult != null && createGroupResultIMResult.getErrorCode() == ErrorCode.ERROR_CODE_SUCCESS) {
                entity.groupId = createGroupResultIMResult.result.getGroup_id();
                organizationEntityRepository.save(entity);
                touchOrganizationVersion();
                LOG.info("Organization group created successfully, id: {}, groupId: {}", id, entity.groupId);
            } else {
                LOG.error("Create group failed, code: {}, msg: {}", 
                    createGroupResultIMResult != null ? createGroupResultIMResult.getErrorCode() : "null",
                    createGroupResultIMResult != null ? createGroupResultIMResult.msg : "null");
                throw new IMServerException();
            }
        } catch (Exception e) {
            LOG.error("Create organization group failed, id: {}, error: {}", id, e.getMessage(), e);
            throw new IMServerException();
        }
        return RestResult.ok(null);
    }


    @Override
    public RestResult dismissOrganizationGroup(int id) throws IMServerException {
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        OrganizationEntity entity = optional.get();
        scopeService.requireManageOrg(entity.id);
        if (entity.status != OrganizationEntity.STATUS_NORMAL) {
            return RestResult.error(ERROR_ORGANIZATION_DISABLED);
        }
        if (StringUtils.isNullOrEmpty(entity.groupId)) {
            return RestResult.error(ERROR_NOT_EXIST);
        }

        String groupId = entity.groupId;
        entity.groupId = null;
        entity.updateDt = System.currentTimeMillis();
        organizationEntityRepository.save(entity);
        touchOrganizationVersion();

        try {
            GroupAdmin.dismissGroup(mAdminId, groupId, null, null);
        } catch (Exception e) {
            e.printStackTrace();
            throw new IMServerException();
        }
        return RestResult.ok(null);
    }

    @Override
    public RestResult repairOrganizationGroup(int id) throws IMServerException {
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        OrganizationEntity entity = optional.get();
        scopeService.requireManageOrg(entity.id);
        if (entity.status != OrganizationEntity.STATUS_NORMAL) {
            return RestResult.error(ERROR_ORGANIZATION_DISABLED);
        }
        if (StringUtils.isNullOrEmpty(entity.groupId)) {
            return RestResult.error(ERROR_NOT_EXIST);
        }

        try {
            //检查群组是否存在
            IMResult<PojoGroupInfo> groupInfoIMResult = GroupAdmin.getGroupInfo(entity.groupId);
            if (groupInfoIMResult.getErrorCode() == ErrorCode.ERROR_CODE_NOT_EXIST) {
                //如果不存在创建
                if (StringUtils.isNullOrEmpty(entity.managerId)) {
                    // 群主必须是真实的IM用户，管理员ID不能当群主
                    return RestResult.error(ERROR_ORG_CREATE_GROUP_NEED_MANAGER);
                }
                PojoGroupInfo groupInfo = new PojoGroupInfo();
                groupInfo.setOwner(entity.managerId);
                groupInfo.setName(entity.name);
                groupInfo.setPortrait(entity.portraitUrl);
                groupInfo.setType(2);
                groupInfo.setMax_member_count(10000);
                IMResult<OutputCreateGroupResult> createGroupResultIMResult = GroupAdmin.createGroup(mAdminId, groupInfo, null, null, null);
                if (createGroupResultIMResult.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                    throw new IMServerException();
                }
            } else if (groupInfoIMResult.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                throw new IMServerException();
            }

            //修正群组名字
            if (!entity.name.equals(groupInfoIMResult.getResult().getName())) {
                GroupAdmin.modifyGroupInfo(mAdminId, entity.groupId, ProtoConstants.ModifyGroupInfoType.Modify_Group_Name, entity.name, null, null);
            }

            //修正群组头像
            boolean portraitEquals = false;
            if (StringUtils.isNullOrEmpty(entity.portraitUrl) && StringUtils.isNullOrEmpty(groupInfoIMResult.getResult().getPortrait())) {
                portraitEquals = true;
            } else if (!StringUtils.isNullOrEmpty(entity.portraitUrl)) {
                portraitEquals = entity.portraitUrl.equals(groupInfoIMResult.getResult().getPortrait());
            }

            if (!portraitEquals) {
                GroupAdmin.modifyGroupInfo(mAdminId, entity.groupId, ProtoConstants.ModifyGroupInfoType.Modify_Group_Portrait, entity.portraitUrl, null, null);
            }

            //获取组织下所有成员
            List<String> members = relationshipEntityRepository.getOrganizationMembers(id);
            if(!StringUtils.isNullOrEmpty(entity.managerId)) {
                //管理员不在组织内？
                members.add(entity.managerId);
            }

            IMResult<OutputGroupMemberList> groupMemberListIMResult = GroupAdmin.getGroupMembers(entity.groupId);
            if (groupMemberListIMResult.getErrorCode() != ErrorCode.ERROR_CODE_SUCCESS) {
                throw new IMServerException();
            }

            //检查群组成员和组织成员的差异
            List<String> tobeRemoveMembers = new ArrayList<>();
            groupMemberListIMResult.getResult().getMembers().forEach(pojoGroupMember -> {
                if (members.contains(pojoGroupMember.getMember_id())) {
                    members.remove(pojoGroupMember.getMember_id());
                } else {
                    tobeRemoveMembers.add(pojoGroupMember.getMember_id());
                }
            });

            //把不在组织的群成员移出群组
            quitGroup(entity.groupId, tobeRemoveMembers);

            //把不在群组的组织成员加入群组
            addGroup(entity.groupId, entity.managerId, members);
        } catch (Exception e) {
            e.printStackTrace();
            throw new IMServerException();
        }

        touchOrganizationVersion();
        return RestResult.ok(null);
    }

    private EmployeeEntity convertEmployee(EmployeePojo employeePojo) {
        EmployeeEntity entity = new EmployeeEntity();
        entity.employeeId = employeePojo.employeeId;
        entity.name = employeePojo.name;
        entity.organizationId = employeePojo.organizationId;
        entity.title = employeePojo.title;
        entity.level = employeePojo.level;
        entity.mobile = employeePojo.mobile;
        entity.email = employeePojo.email;
        entity.office = employeePojo.office;
        entity.city = employeePojo.city;
        entity.ext = employeePojo.ext;
        entity.jobNumber = employeePojo.jobNumber;
        entity.joinTime = employeePojo.joinTime;
        entity.type = employeePojo.type;
        entity.portraitUrl = employeePojo.portraitUrl;
        entity.sort = employeePojo.sort;
        entity.gender = employeePojo.gender;
        entity.createDt = employeePojo.createDt;
        entity.updateDt = employeePojo.updateDt;
        return entity;
    }

    /**
     * 员工实体 → POJO（简化路径，不带公司上下文）。
     *
     * <p>高管标记按公司维度，只能在知道公司时通过 EmployeeViewAssembler 计算；
     * 这里没有公司上下文，统一置 false，避免把全局标记误当成当前公司的高管。
     */
    private EmployeePojo convertEmployee(EmployeeEntity entity) {
        EmployeePojo pojo = new EmployeePojo();
        pojo.employeeId = entity.employeeId;
        pojo.name = entity.name;
        pojo.organizationId = entity.organizationId;
        pojo.title = entity.title;
        pojo.level = entity.level;
        pojo.mobile = entity.mobile;
        pojo.email = entity.email;
        pojo.office = entity.office;
        pojo.ext = entity.ext;
        pojo.city = entity.city;
        pojo.portraitUrl = entity.portraitUrl;
        pojo.jobNumber = entity.jobNumber;
        pojo.joinTime = entity.joinTime;
        pojo.type = entity.type;
        pojo.sort = entity.sort;
        pojo.gender = entity.gender;
        pojo.createDt = entity.createDt;
        pojo.updateDt = entity.updateDt;
        pojo.executive = false;
        return pojo;
    }

    @FunctionalInterface
    private interface ImCall<T> {
        IMResult<T> execute() throws Exception;
    }

    private <T> IMResult<T> retryImCall(ImCall<T> call, String desc) throws Exception {
        int maxRetries = 5;
        long sleepMs = 500;
        for (int i = 0; i < maxRetries; i++) {
            IMResult<T> result = call.execute();
            if (result.getErrorCode() == ErrorCode.ERROR_CODE_OVER_FREQUENCY) {
                if (i < maxRetries - 1) {
                    LOG.warn("IM call over frequency, retry {}/{} after {}ms: {}", i + 1, maxRetries, sleepMs, desc);
                    Thread.sleep(sleepMs);
                    if(sleepMs < 3000) {
                        sleepMs *= 2;
                    }
                    continue;
                }
            }
            return result;
        }
        return null;
    }

    @Override
    public RestResult createEmployee(EmployeePojo employeePojo) throws Exception {
        return employeeDomainService.create(employeePojo);
    }

    @Override
    public RestResult updateEmployee(EmployeePojo employeePojo) throws Exception {
        return employeeDomainService.update(employeePojo);
    }

    @Override
    public RestResult moveEmployee(String employeeId, List<Integer> organizations) throws Exception {
        return employeeDomainService.move(employeeId, organizations);
    }

    @Override
    public RestResult queryEmployee(String employeeId) {
        LOG.debug("Service: queryEmployee, employeeId: {}", employeeId);
        Optional<EmployeeEntity> optionalEmployee = employeeEntityRepository.findById(employeeId);
        if (!optionalEmployee.isPresent()) {
            LOG.warn("Query employee failed - not exist: {}", employeeId);
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ReadScope scope = scopeService.resolveReadScope();
        if (!canReadEmployee(scope, employeeId)) {
            LOG.warn("Query employee denied - out of scope: {}", employeeId);
            return RestResult.error(ERROR_NO_RIGHT);
        }
        EmployeePojo pojo = employeeViewAssembler.assemble(optionalEmployee.get(), scope, null);
        ScopeContext adminScope = adminScopeOrNull();
        if (adminScope != null) {
            pojo.globalProfileEditable = scopeService.canEditGlobalProfile(adminScope, employeeId);
        }
        return RestResult.ok(pojo);
    }

    @Override
    public RestResult queryEmployeeEx(String employeeId) {
        EmployeeWithRelationship result = new EmployeeWithRelationship();
        Optional<EmployeeEntity> optionalEmployee = employeeEntityRepository.findById(employeeId);
        if (!optionalEmployee.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ReadScope scope = scopeService.resolveReadScope();
        if (!canReadEmployee(scope, employeeId)) {
            return RestResult.error(ERROR_NO_RIGHT);
        }
        result.employee = employeeViewAssembler.assemble(optionalEmployee.get(), scope, null);
        ScopeContext adminScope = adminScopeOrNull();
        if (adminScope != null) {
            result.employee.globalProfileEditable = scopeService.canEditGlobalProfile(adminScope, employeeId);
        }
        List<RelationshipEntity> entities = relationshipEntityRepository.getEmployeeRelationships(employeeId);
        result.relationships = new ArrayList<>();
        for (RelationshipEntity entity : entities) {
            if (scope.isAll() || scope.canReadOrgMembers(entity.organizationId)) {
                result.relationships.add(convertRelationship(entity));
            }
        }
        return RestResult.ok(result);
    }

    @Override
    public RestResult queryListEmployee(List<String> employeeIds) {
        ReadScope scope = scopeService.resolveReadScope();
        Iterable<EmployeeEntity> entities = employeeEntityRepository.findAllById(employeeIds);
        List<EmployeeEntity> readable = new ArrayList<>();
        for (EmployeeEntity employeeEntity : entities) {
            if (canReadEmployee(scope, employeeEntity.employeeId)) {
                readable.add(employeeEntity);
            }
        }
        return RestResult.ok(employeeViewAssembler.assemble(readable, scope, null));
    }

    @Override
    public RestResult deleteEmployee(String employeeId, boolean destroyIMUser) throws Exception {
        return employeeDomainService.deleteGlobal(employeeId, destroyIMUser);
    }

    @Override
    public RestResult searchEmployee(String keyword, int organizationId, boolean root, int page, int count) {
        if (page < 0) {
            page = 0;
        }
        if (count <= 0) {
            count = 20;
        }
        ReadScope scope = scopeService.resolveReadScope();
        Pageable pageable = PageRequest.of(page, count);
        String searchKeyword = keyword == null ? null : keyword.trim();
        Page<EmployeeEntity> entityPage;
        if (!StringUtils.isNullOrEmpty(searchKeyword)) {
            String nameKeyword = escapeLikeKeyword(searchKeyword);
            if (organizationId > 0) {
                if (!scope.canReadOrgMembers(organizationId)) {
                    return RestResult.error(ERROR_NO_RIGHT);
                }
                if (root) {
                    entityPage = employeeEntityRepository.searchByKeywordAndOrganizationRoot(nameKeyword, searchKeyword, organizationId, pageable);
                } else {
                    entityPage = employeeEntityRepository.searchByKeywordAndOrganization(nameKeyword, searchKeyword, organizationId, pageable);
                }
            } else if (scope.isAll()) {
                entityPage = employeeEntityRepository.searchByKeyword(nameKeyword, searchKeyword, pageable);
            } else {
                Set<Integer> orgIds = scope.queryOrgIds();
                if (orgIds == null || orgIds.isEmpty()) {
                    return RestResult.ok(emptyEmployeePage(page));
                }
                entityPage = root
                        ? employeeEntityRepository.searchByKeywordAndOrganizationsBottom(nameKeyword, searchKeyword, orgIds, pageable)
                        : employeeEntityRepository.searchByKeywordAndOrganizations(nameKeyword, searchKeyword, orgIds, pageable);
            }
        } else {
            if (organizationId > 0) {
                if (!scope.canReadOrgMembers(organizationId)) {
                    return RestResult.error(ERROR_NO_RIGHT);
                }
                entityPage = root
                        ? employeeEntityRepository.searchByOrganizationRoot(organizationId, pageable)
                        : employeeEntityRepository.searchByOrganization(organizationId, pageable);
            } else if (scope.isAll()) {
                entityPage = employeeEntityRepository.searchByOrganization(organizationId, pageable);
            } else {
                Set<Integer> orgIds = scope.queryOrgIds();
                if (orgIds == null || orgIds.isEmpty()) {
                    return RestResult.ok(emptyEmployeePage(page));
                }
                entityPage = employeeEntityRepository.searchByOrganizations(orgIds, pageable);
            }
        }

        PageResponse<EmployeePojo> response = new PageResponse<>();
        response.totalPages = entityPage.getTotalPages();
        response.totalCount = (int) entityPage.getTotalElements();
        response.currentPage = page;
        Integer preferredCompanyId = organizationId > 0 ? organizationTreeCache.companyOf(organizationId) : null;
        if (preferredCompanyId != null && preferredCompanyId <= 0) {
            preferredCompanyId = null;
        }
        response.contents = employeeViewAssembler.assemble(entityPage.getContent(), scope, preferredCompanyId);
        ScopeContext adminScope = adminScopeOrNull();
        if (adminScope != null) {
            for (EmployeePojo pojo : response.contents) {
                pojo.globalProfileEditable = scopeService.canEditGlobalProfile(adminScope, pojo.employeeId);
            }
        }
        return RestResult.ok(response);
    }

    /**
     * 转义用户输入里的 LIKE 通配符，避免输入 % / _ 把整张表都搜出来。
     * 对应 SQL 使用 {@code escape '!'}，所以这里也把 ! 自身转义。
     */
    private String escapeLikeKeyword(String keyword) {
        return keyword.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    // ------------------------------------------------------------------ 高管名单

    @Override
    public RestResult listExecutives(int companyId) {
        if (companyId <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        ScopeContext adminScope = scopeService.requireAdminScope();
        if (!adminScope.canViewCompany(companyId)) {
            return RestResult.error(ERROR_NO_RIGHT);
        }
        ReadScope scope = scopeService.resolveReadScope();
        List<EmployeeEntity> employees = executiveRepository.findExecutiveEmployees(companyId);
        Map<String, Long> createdAt = new HashMap<>();
        executiveRepository.findByCompanyId(companyId)
                .forEach(executive -> createdAt.put(executive.employeeId, executive.createdAt));
        List<ExecutivePojo> list = new ArrayList<>();
        for (EmployeeEntity employee : employees) {
            if (!canReadEmployee(scope, employee.employeeId)) {
                continue;
            }
            EmployeePojo view = employeeViewAssembler.assemble(employee, scope, companyId);
            ExecutivePojo pojo = new ExecutivePojo();
            pojo.employeeId = view.employeeId;
            pojo.companyId = companyId;
            pojo.name = view.name;
            pojo.mobile = view.mobile;
            pojo.title = view.title;
            pojo.portraitUrl = view.portraitUrl;
            pojo.organizationId = view.organizationId;
            OrganizationEntity department = organizationTreeCache.node(view.organizationId);
            pojo.departmentName = department == null ? null : department.name;
            pojo.createdAt = createdAt.getOrDefault(view.employeeId, 0L);
            list.add(pojo);
        }
        return RestResult.ok(list);
    }

    @Override
    public RestResult addExecutives(int companyId, List<String> employeeIds) {
        if (companyId <= 0) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        if (employeeIds == null || employeeIds.isEmpty()) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        ScopeContext scope = scopeService.requireWritableAdmin();
        if (!scope.canManageCompany(companyId)) {
            return RestResult.result(ERROR_NO_RIGHT.code, "没有权限管理该公司的高管", null);
        }
        Set<String> distinct = new LinkedHashSet<>(employeeIds);
        distinct.removeIf(id -> id == null || id.trim().isEmpty());
        if (distinct.isEmpty()) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        List<String> notInCompany = new ArrayList<>();
        for (String employeeId : distinct) {
            try {
                scopeService.requireManageEmployee(employeeId);
            } catch (cn.wildfirechat.org.exception.ScopeDeniedException e) {
                return RestResult.result(ERROR_NO_RIGHT.code, "没有权限操作员工：" + employeeId, null);
            }
            boolean inCompany = employmentRepository
                    .findByEmployeeIdAndCompanyId(employeeId, companyId)
                    .filter(employment -> employment.status == EmploymentEntity.STATUS_ACTIVE)
                    .isPresent();
            if (!inCompany) {
                notInCompany.add(employeeId);
            }
        }
        if (!notInCompany.isEmpty()) {
            return RestResult.result(ERROR_INVALID_PARAMETER.code,
                    "以下员工不属于该公司，不能设为该公司高管：" + String.join("、", notInCompany), null);
        }
        Set<String> alreadyExecutive = new HashSet<>(
                executiveRepository.findExistingExecutiveIds(companyId, distinct));
        long now = System.currentTimeMillis();
        List<ExecutiveEntity> toSave = new ArrayList<>();
        for (String employeeId : distinct) {
            if (alreadyExecutive.contains(employeeId)) {
                continue;
            }
            ExecutiveEntity entity = new ExecutiveEntity();
            entity.employeeId = employeeId;
            entity.companyId = companyId;
            entity.createdAt = now;
            toSave.add(entity);
        }
        executiveRepository.saveAll(toSave);
        // 高管标记是客户端通讯录数据的一部分，变更后要 bump 版本号，让客户端刷新缓存
        touchOrganizationVersion();
        Map<String, Object> result = new HashMap<>();
        result.put("added", toSave.size());
        result.put("total", executiveRepository.countByCompanyId(companyId));
        return RestResult.ok(result);
    }

    @Override
    public RestResult deleteExecutive(int companyId, String employeeId) {
        if (companyId <= 0 || employeeId == null || employeeId.trim().isEmpty()) {
            return RestResult.error(ERROR_INVALID_PARAMETER);
        }
        ScopeContext scope = scopeService.requireWritableAdmin();
        if (!scope.canManageCompany(companyId)) {
            return RestResult.result(ERROR_NO_RIGHT.code, "没有权限管理该公司的高管", null);
        }
        executiveRepository.findById(new ExecutiveId(employeeId, companyId))
                .ifPresent(executiveRepository::delete);
        // 高管标记是客户端通讯录数据的一部分，变更后要 bump 版本号，让客户端刷新缓存
        touchOrganizationVersion();
        return RestResult.ok(null);
    }

    private RelationshipPojo convertRelationship(RelationshipEntity entity) {
        RelationshipPojo pojo = new RelationshipPojo();
        pojo.employeeId = entity.employeeId;
        pojo.organizationId = entity.organizationId;
        pojo.depth = entity.depth;
        pojo.bottom = entity.bottom;
        pojo.parentOrganizationId = entity.parentOrganizationId;
        return pojo;
    }

    @Override
    public RestResult queryEmployeeRelationship(String employeeId) {
        ReadScope scope = scopeService.resolveReadScope();
        if (!canReadEmployee(scope, employeeId)) {
            return RestResult.error(ERROR_NO_RIGHT);
        }
        List<RelationshipEntity> entities = relationshipEntityRepository.getEmployeeRelationships(employeeId);
        List<RelationshipPojo> pojos = new ArrayList<>();
        for (RelationshipEntity entity : entities) {
            if (scope.isAll() || scope.canReadOrgMembers(entity.organizationId)) {
                pojos.add(convertRelationship(entity));
            }
        }
        return RestResult.ok(pojos);
    }


    private static class ImportRow {
        String userId;
        String name;
        String mobile;
        String email;
        String department;
        String jobNumber;
        String gender;
        String city;
        String type;
        String manager;
        String office;
        String ext;
        String joinTime;
        String title;
        String level;
        String password;
    }

    private static final int IMPORT_QUERY_BATCH_SIZE = 1000;

    private List<String> findExistingMobilesInBatches(Collection<String> mobiles) {
        List<String> existing = new ArrayList<>();
        List<String> mobileList = new ArrayList<>(mobiles);
        for (int i = 0; i < mobileList.size(); i += IMPORT_QUERY_BATCH_SIZE) {
            List<String> batch = mobileList.subList(i, Math.min(i + IMPORT_QUERY_BATCH_SIZE, mobileList.size()));
            existing.addAll(employeeEntityRepository.findExistingMobiles(batch));
        }
        return existing;
    }

    private List<String> findExistingEmployeeIdsInBatches(Collection<String> employeeIds) {
        List<String> existing = new ArrayList<>();
        List<String> idList = new ArrayList<>(employeeIds);
        for (int i = 0; i < idList.size(); i += IMPORT_QUERY_BATCH_SIZE) {
            List<String> batch = idList.subList(i, Math.min(i + IMPORT_QUERY_BATCH_SIZE, idList.size()));
            existing.addAll(employeeEntityRepository.findExistingEmployeeIds(batch));
        }
        return existing;
    }

    @Override
    public RestResult importOrganization(MultipartFile file) {
        LOG.info("Service: importOrganization, fileName: {}, size: {}", file.getOriginalFilename(), file.getSize());
        try {
            String jobId = UUID.randomUUID().toString();
            if (file.getSize() > MAX_IMPORT_FILE_SIZE) {
                return RestResult.result(ERROR_INVALID_PARAMETER, "导入文件不能超过 20MB");
            }
            String originalName = file.getOriginalFilename();
            String lowerName = originalName == null ? "" : originalName.toLowerCase(Locale.ROOT);
            // 只接受 Excel 文件，后缀由服务端决定，不把客户端文件名拼进临时文件路径
            if (!lowerName.endsWith(".xlsx") && !lowerName.endsWith(".xls")) {
                return RestResult.result(ERROR_INVALID_PARAMETER, "只能导入 Excel 文件");
            }
            File tempFile = File.createTempFile("import_", lowerName.endsWith(".xlsx") ? ".xlsx" : ".xls");
            file.transferTo(tempFile);

            long now = System.currentTimeMillis();
            ImportJobEntity entity = new ImportJobEntity();
            entity.jobId = jobId;
            entity.status = ImportJob.STATUS_PENDING;
            entity.createDt = now;
            entity.updateDt = now;
            entity.operatorAccount = getUserId();
            importJobRepository.save(entity);

            cleanupOldImportJobs();

            ImportJob job = new ImportJob();
            job.setJobId(jobId);
            job.setStatus(ImportJob.STATUS_PENDING);
            job.setCreateTime(now);
            job.setUpdateTime(now);

            String operatorId = getUserId();
            final ScopeContext importScope = operatorId == null ? ScopeContext.empty() : scopeService.adminScopeOf(operatorId);

            importExecutor.submit(() -> {
                ScopeService.setThreadScope(importScope);
                AtomicBoolean finished = new AtomicBoolean(false);
                Thread flushThread = new Thread(() -> {
                    while (!finished.get()) {
                        try {
                            Thread.sleep(1000);
                            syncJobToDb(job);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                });
                flushThread.setName("import-job-flusher-" + jobId);
                flushThread.setDaemon(true);
                flushThread.start();

                try {
                    job.setStatus(ImportJob.STATUS_PROCESSING);
                    job.setUpdateTime(System.currentTimeMillis());
                    syncJobToDb(job);

                    RestResult result = runImportTwoPhase(tempFile, job, importScope, operatorId);
                    if (result.getCode() == SUCCESS.code) {
                        if (job.getFailCount() > 0) {
                            job.setStatus(ImportJob.STATUS_FAILED);
                            job.setErrorMessage("导入执行完成，但有 " + job.getFailCount() + " 行失败，详见失败明细");
                        } else {
                            job.setStatus(ImportJob.STATUS_SUCCESS);
                        }
                    } else {
                        job.setStatus(ImportJob.STATUS_FAILED);
                        Object res = result.getResult();
                        job.setErrorMessage(res != null ? res.toString() : result.getMessage());
                    }
                } catch (Exception e) {
                    LOG.error("Import job {} failed, error: {}", jobId, e.getMessage(), e);
                    job.setStatus(ImportJob.STATUS_FAILED);
                    job.setErrorMessage(buildImportErrorDetail(e));
                } finally {
                    ScopeService.clearThreadScope();
                    finished.set(true);
                    try {
                        flushThread.join(3000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    job.setUpdateTime(System.currentTimeMillis());
                    syncJobToDb(job);

                    try {
                        String logDesc = "总人数：" + job.getTotal()
                            + "，成功：" + job.getSuccessCount()
                            + "，失败：" + job.getFailCount()
                            + "，部门数：" + job.getDepartmentCount();
                        recordOpLog(operatorId, "批量导入完成", logDesc, ImportJob.STATUS_SUCCESS.equals(job.getStatus()));
                    } catch (Exception e) {
                        LOG.error("Failed to record import completion log: {}", e.getMessage(), e);
                    }

                    if (!tempFile.delete()) {
                        LOG.warn("Failed to delete temp import file: {}", tempFile.getAbsolutePath());
                    }
                }
            });

            return RestResult.ok(jobId);
        } catch (Exception e) {
            LOG.error("Import organization failed: {}", e.getMessage(), e);
            return RestResult.error(ERROR_SERVER_ERROR);
        }
    }

    private void syncJobToDb(ImportJob job) {
        try {
            ImportJobEntity entity = importJobRepository.findById(job.getJobId()).orElse(new ImportJobEntity());
            entity.jobId = job.getJobId();
            entity.status = job.getStatus();
            entity.total = job.getTotal();
            entity.processed = job.getProcessed();
            entity.successCount = job.getSuccessCount();
            entity.failCount = job.getFailCount();
            entity.departmentCount = job.getDepartmentCount();
            entity.errorMessage = job.getErrorMessage();
            entity.failDetails = job.getFailDetails() == null || job.getFailDetails().isEmpty() ? null : new Gson().toJson(job.getFailDetails());
            entity.createDt = job.getCreateTime();
            entity.updateDt = job.getUpdateTime();
            importJobRepository.save(entity);
        } catch (Exception e) {
            LOG.error("Failed to sync import job {} to db, error: {}", job.getJobId(), e.getMessage(), e);
        }
    }

    private void cleanupOldImportJobs() {
        try {
            long deadline = System.currentTimeMillis() - 24 * 60 * 60 * 1000;
            Iterable<ImportJobEntity> allJobs = importJobRepository.findAll();
            for (ImportJobEntity entity : allJobs) {
                if ((ImportJob.STATUS_SUCCESS.equals(entity.status) || ImportJob.STATUS_FAILED.equals(entity.status))
                    && entity.updateDt < deadline) {
                    try {
                        importJobErrorRepository.deleteByJobId(entity.jobId);
                    } catch (Exception e) {
                        LOG.warn("cleanup import errors failed, job: {}", entity.jobId);
                    }
                    importJobRepository.delete(entity);
                }
            }
        } catch (Exception e) {
            LOG.error("Failed to cleanup old import jobs: {}", e.getMessage(), e);
        }
    }

    private ImportJob convertToImportJob(ImportJobEntity entity) {
        ImportJob job = new ImportJob();
        job.setJobId(entity.jobId);
        job.setStatus(entity.status);
        job.setTotal(entity.total);
        job.setProcessed(entity.processed);
        job.setSuccessCount(entity.successCount);
        job.setFailCount(entity.failCount);
        job.setDepartmentCount(entity.departmentCount);
        job.setErrorMessage(entity.errorMessage);
        if (!StringUtils.isNullOrEmpty(entity.failDetails)) {
            try {
                List<String> details = new Gson().fromJson(entity.failDetails, List.class);
                job.setFailDetails(details);
            } catch (Exception e) {
                LOG.error("Failed to parse import job fail details: {}", e.getMessage(), e);
                job.setFailDetails(new ArrayList<>());
            }
        } else {
            job.setFailDetails(new ArrayList<>());
        }
        job.setCreateTime(entity.createDt);
        job.setUpdateTime(entity.updateDt);
        return job;
    }

    @Override
    public RestResult queryImportJob(String jobId) {
        Optional<ImportJobEntity> optional = importJobRepository.findById(jobId);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ImportJobEntity entity = optional.get();
        ScopeContext scope = scopeService.requireAdminScope();
        if (!scope.isPlatformAdmin()) {
            String current = scopeService.currentAccount();
            if (entity.operatorAccount == null || !entity.operatorAccount.equals(current)) {
                LOG.warn("query import job denied: job {} belongs to {}", jobId, entity.operatorAccount);
                return RestResult.error(ERROR_NO_RIGHT);
            }
        }
        return RestResult.ok(convertToImportJob(entity));
    }

    private RestResult importOrganizationInternal(File tempFile, ImportJob job, ScopeContext importScope) {
        LOG.info("Service: importOrganizationInternal, file: {}", tempFile.getAbsolutePath());
        try (FileInputStream fis = new FileInputStream(tempFile)) {
            XSSFWorkbook sourceWorkbook = new XSSFWorkbook(fis);
            Iterator<Row> it = sourceWorkbook.getSheetAt(0).rowIterator();
            int currentRow = 0;

            List<OrganizationTree> trees = new ArrayList<>();
            Map<String, EmployeeModel> employeeUserIdMap = new HashMap<>();
            Map<String, EmployeeModel> employeeMobileMap = new HashMap<>();
            Map<String, EmployeeModel> employeeEmailMap = new HashMap<>();
            int employeeSort = 0;
            int departmentSort = 0;

            // 判断是否为首次导入，首次导入时跳过本地存在检查
            boolean firstImport = employeeEntityRepository.count() == 0;

            // 第一遍：读取并缓存所有行，同时收集需要去重校验的手机号和用户ID
            List<ImportRow> rows = new ArrayList<>();
            Set<String> allMobiles = new HashSet<>();
            Set<String> allUserIds = new HashSet<>();
            while (it.hasNext()) {
                Row row = it.next();
                if (currentRow == 0) {
                    LOG.info("读取表的说明");
                } else if (currentRow == 1) {
                    LOG.info("读取表头");
                } else {
                    LOG.info("读取表内容");
                    //读取出来所有数据
                    int index = 0;
                    ImportRow importRow = new ImportRow();
                    importRow.userId = getStringValue(row.getCell(index++));
                    importRow.name = getStringValue(row.getCell(index++));
                    importRow.mobile = getStringValue(row.getCell(index++));
                    importRow.email = getStringValue(row.getCell(index++));
                    importRow.department = getStringValue(row.getCell(index++)).replace("，", ",").trim();
                    importRow.jobNumber = getStringValue(row.getCell(index++));
                    importRow.gender = getStringValue(row.getCell(index++));
                    importRow.city = getStringValue(row.getCell(index++));
                    importRow.type = getStringValue(row.getCell(index++));
                    importRow.manager = getStringValue(row.getCell(index++)).replace("，", ",").trim();
                    importRow.office = getStringValue(row.getCell(index++));
                    importRow.ext = getStringValue(row.getCell(index++));
                    importRow.joinTime = getStringValue(row.getCell(index++));
                    importRow.title = getStringValue(row.getCell(index++));
                    importRow.level = getStringValue(row.getCell(index++));
                    importRow.password = getStringValue(row.getCell(index++));

                    if(StringUtils.isNullOrEmpty(importRow.mobile) && StringUtils.isNullOrEmpty(importRow.name) && StringUtils.isNullOrEmpty(importRow.department)) {
                        //空行
                        continue;
                    }

                    //检查电话号码是否为空
                    if (StringUtils.isNullOrEmpty(importRow.mobile)) {
                        return RestResult.result(ERROR_SERVER_ERROR, importRow.name + " 电话号码不能为空");
                    }

                    rows.add(importRow);
                    allMobiles.add(importRow.mobile);
                    if (!StringUtils.isNullOrEmpty(importRow.userId)) {
                        allUserIds.add(importRow.userId);
                    }
                }
                currentRow++;
            }

            // 非首次导入时，批量检查数据库中是否已存在该员工
            if (!firstImport) {
                if (!allMobiles.isEmpty()) {
                    List<String> existingMobiles = findExistingMobilesInBatches(allMobiles);
                    if (!existingMobiles.isEmpty()) {
                        String mobiles = String.join(", ", existingMobiles);
                        return RestResult.result(ERROR_SERVER_ERROR, "以下电话号码已存在：" + mobiles);
                    }
                }

                if (!allUserIds.isEmpty()) {
                    List<String> existingUserIds = findExistingEmployeeIdsInBatches(allUserIds);
                    if (!existingUserIds.isEmpty()) {
                        String userIds = String.join(", ", existingUserIds);
                        return RestResult.result(ERROR_SERVER_ERROR, "以下用户ID已存在：" + userIds);
                    }
                }
            }

            // 第二遍：处理组织结构和员工数据
            for (ImportRow importRow : rows) {
                String userId = importRow.userId;
                String name = importRow.name;
                String mobile = importRow.mobile;
                String email = importRow.email;
                String department = importRow.department;
                String jobNumber = importRow.jobNumber;
                String gender = importRow.gender;
                String city = importRow.city;
                String type = importRow.type;
                String manager = importRow.manager;
                String office = importRow.office;
                String ext = importRow.ext;
                String joinTime = importRow.joinTime;
                String title = importRow.title;
                String level = importRow.level;
                String password = importRow.password;

                EmployeeModel employeeModel = employeeMobileMap.get(mobile);
                if (employeeModel != null) {
                    return RestResult.result(ERROR_SERVER_ERROR, mobile + " 重复的电话号码");
                }

                //检查是否存在邮箱重复
                if (!StringUtils.isNullOrEmpty(email)) {
                    employeeModel = employeeEmailMap.get(email);
                    if (employeeModel != null) {
                        return RestResult.result(ERROR_SERVER_ERROR, email + " 重复的邮箱");
                    }
                }

                //检查是否存在用户ID重复
                if (!StringUtils.isNullOrEmpty(userId)) {
                    employeeModel = employeeUserIdMap.get(userId);
                    if (employeeModel != null) {
                        return RestResult.result(ERROR_SERVER_ERROR, userId + " 重复的用户ID");
                    }
                }

                //创建用户数据
                EmployeeEntity employeeEntity = new EmployeeEntity();
                employeeEntity.employeeId = userId;
                employeeEntity.name = name;
                employeeEntity.mobile = mobile;
                employeeEntity.email = email;
                employeeEntity.jobNumber = jobNumber;
                employeeEntity.gender = StringUtils.isNullOrEmpty(gender) ? 0 : (gender.equals("男") ? 1 : 2);
                employeeEntity.city = city;
                employeeEntity.type = "正式".equals(type) ? 0 : 1;
                employeeEntity.office = office;
                employeeEntity.ext = ext;
                employeeEntity.joinTime = joinTime;
                employeeEntity.title = title;
                employeeEntity.level = 0;
                employeeEntity.sort = ++employeeSort;
                if(!StringUtils.isNullOrEmpty(level)) {
                    try {
                        employeeEntity.level = Integer.parseInt(level);
                    } catch (NumberFormatException e) {
                        e.printStackTrace();
                    }
                }

                //创建用户model
                employeeModel = new EmployeeModel(employeeEntity);
                employeeModel.password = password;
                employeeMobileMap.put(mobile, employeeModel);
                if (!StringUtils.isNullOrEmpty(email)) {
                    employeeEmailMap.put(email, employeeModel);
                }
                if (!StringUtils.isNullOrEmpty(userId)) {
                    employeeUserIdMap.put(userId, employeeModel);
                }

                //处理部门路径和是否部门负责人
                department = department.replace("，", ",").trim();
                String[] paths = department.split(",");
                String[] mgs = manager.split(",");
                if (paths.length == 0) {
                    return RestResult.result(ERROR_SERVER_ERROR, name + " 部门路径不存在");
                }
                if (paths.length != mgs.length) {
                    if(mgs.length == 1 && StringUtils.isNullOrEmpty(mgs[0])) {
                        mgs = new String[paths.length];
                        for (int i = 0; i < paths.length; i++) {
                            mgs[i] = "否";
                        }
                    } else {
                        return RestResult.result(ERROR_SERVER_ERROR, name + " 部门和负责人数量不匹配");
                    }
                }

                //循环处理部门路径
                for (int i = 0; i < paths.length; i++) {
                    String path = paths[i].trim();
                    if (StringUtils.isNullOrEmpty(path)) {
                        return RestResult.result(ERROR_SERVER_ERROR, name + " 部门路径不正确");
                    }
                    String mg = mgs[i].trim();

                    String[] departNameArray = path.split("/");
                    OrganizationTree currentNode = null;
                    for (String departName : departNameArray) {
                        departName = departName.trim();
                        if (StringUtils.isNullOrEmpty(departName)) {
                            return RestResult.result(ERROR_SERVER_ERROR, name + " 部门名称为空");
                        }

                        if (currentNode == null) {
                            //寻找根路径
                            for (OrganizationTree tree : trees) {
                                if (tree.entity.name.equals(departName)) {
                                    currentNode = tree;
                                    break;
                                }
                            }

                            //如果根路径不存在，创建
                            if (currentNode == null) {
                                OrganizationEntity organizationEntity = new OrganizationEntity();
                                organizationEntity.name = departName;
                                organizationEntity.sort = ++departmentSort;
                                currentNode = new OrganizationTree((organizationEntity));
                                trees.add(currentNode);
                            }
                            continue;
                        }

                        boolean existNode = false;
                        for (OrganizationTree node : currentNode.nodes) {
                            if (node.entity.name.equals(departName)) {
                                currentNode = node;
                                existNode = true;
                                break;
                            }
                        }
                        if (!existNode) {
                            OrganizationEntity organizationEntity = new OrganizationEntity();
                            organizationEntity.name = departName;
                            organizationEntity.sort = ++departmentSort;
                            OrganizationTree tree = new OrganizationTree((organizationEntity));
                            tree.parent = currentNode;
                            currentNode.nodes.add(tree);
                            currentNode = tree;
                        }
                    }
                    if (currentNode != null) {
                        currentNode.leaves.add(employeeModel);
                        if ("是".equals(mg)) {
                            currentNode.manager = employeeModel;
                        }
                        employeeModel.organizationTrees.add(currentNode);
                    } else {
                        LOG.error("should not here");
                    }
                }
            }

            int departmentCount = countOrganizationTreeNodes(trees);
            String scopeError = validateImportScope(trees, importScope);
            if (scopeError != null) {
                LOG.warn("import scope validation failed: {}", scopeError);
                return RestResult.result(ERROR_NO_RIGHT, scopeError);
            }
            job.setDepartmentCount(departmentCount);
            saveOrganization(trees, employeeMobileMap, job);
            LOG.info("Organization imported successfully");
            return RestResult.ok(null);
        } catch (IOException e) {
            LOG.error("Import organization failed - IO error: {}", e.getMessage(), e);
            return RestResult.result(ERROR_SERVER_ERROR, buildImportErrorDetail(e));
        } catch (Exception e) {
            LOG.error("Import organization failed: {}", e.getMessage(), e);
            return RestResult.result(ERROR_SERVER_ERROR, buildImportErrorDetail(e));
        }
    }

    //导入失败时写入 error_message 的详细信息：异常类型、消息和完整堆栈，超长截断到列上限
    private static String buildImportErrorDetail(Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String detail = sw.toString();
        int maxLen = 4000;
        return detail.length() > maxLen ? detail.substring(0, maxLen) : detail;
    }

    private int countOrganizationTreeNodes(List<OrganizationTree> trees) {
        int count = 0;
        for (OrganizationTree tree : trees) {
            count += countOrganizationTreeNodes(tree);
        }
        return count;
    }

    private int countOrganizationTreeNodes(OrganizationTree tree) {
        if (tree == null) {
            return 0;
        }
        int count = 1;
        for (OrganizationTree node : tree.nodes) {
            count += countOrganizationTreeNodes(node);
        }
        return count;
    }

    private void saveOrganization(List<OrganizationTree> trees, Map<String, EmployeeModel> employeeMobileMap, ImportJob job) throws Exception {
        //先保存组织
        LOG.info("Save organizations");
        for (OrganizationTree tree : trees) {
            importOrganization(tree);
        }

        //再保存员工
        LOG.info("Save employees");
        if (job != null) {
            job.setTotal(job.getDepartmentCount() + employeeMobileMap.size());
            job.setProcessed(job.getDepartmentCount());
            job.setUpdateTime(System.currentTimeMillis());
        }
        importEmployees(employeeMobileMap, job);

        //更新组织的负责人
        LOG.info("Update organization manager");
        for (OrganizationTree tree : trees) {
            importOrganizationManager(tree);
        }

        //更新组织的人数
        LOG.info("Update organization member count");
        for (OrganizationTree tree : trees) {
            importOrganizationMemberCount(tree);
        }
    }

    private void importOrganization(OrganizationTree tree) throws Exception {
        OrganizationEntity entity = tree.entity;
        entity.createDt = System.currentTimeMillis();
        entity.updateDt = entity.createDt;

        int parentId = 0;
        if (tree.parent != null) {
            if (tree.parent.entity.id > 0) {
                parentId = tree.parent.entity.id;
            } else {
                LOG.error("should not be here!");
            }
        }
        entity.parentId = parentId;

        //根据父节点id判断同名节点是否已存在，存在则复用已有节点，避免重复创建
        OrganizationEntity existing = findExistingOrganization(parentId, entity.name);
        if (existing != null) {
            entity.id = existing.id;
            LOG.info("Organization {} already exists under parent {}, reuse id {}", entity.name, parentId, existing.id);
        } else {
            entity.id = 0;
            LOG.info("Save organization {}", entity.name);
            organizationEntityRepository.save(entity);
        }

        for (OrganizationTree node : tree.nodes) {
            importOrganization(node);
        }
    }

    //在指定父节点下查找同名的已有组织节点
    private OrganizationEntity findExistingOrganization(int parentId, String name) {
        if (StringUtils.isNullOrEmpty(name)) {
            return null;
        }
        List<OrganizationEntity> siblings = organizationEntityRepository.findAllByParentId(parentId);
        for (OrganizationEntity sibling : siblings) {
            if (name.equals(sibling.name)) {
                return sibling;
            }
        }
        return null;
    }

    private void importOrganizationManager(OrganizationTree tree) throws Exception {
        if (tree.manager != null) {
            tree.entity.managerId = tree.manager.employee.employeeId;
            updateOrganization(convertOrganization(tree.entity));
        }
        for (OrganizationTree node : tree.nodes) {
            importOrganizationManager(node);
        }
    }

    private void importOrganizationMemberCount(OrganizationTree tree) throws IMServerException {
        organizationEntityRepository.updateOrganizationMemberCount(tree.entity.id);
        for (OrganizationTree node : tree.nodes) {
            importOrganizationMemberCount(node);
        }
    }

    private void importEmployees(Map<String, EmployeeModel> employeeMobileMap, ImportJob job) throws Exception {
        int total = employeeMobileMap.size();
        AtomicInteger current = new AtomicInteger(0);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        int departmentOffset = job != null ? job.getDepartmentCount() : 0;

        int nThreads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(nThreads);
        List<Future<?>> futures = new ArrayList<>();

        for (EmployeeModel employeeModel : employeeMobileMap.values()) {
            Future<?> future = executor.submit(() -> {
                try {
                    int c = current.incrementAndGet();
                    LOG.info("importEmployees of {}, progress: {}/{}", employeeModel.employee.name, c, total);
                    if (!employeeModel.organizationTrees.isEmpty()) {
                        employeeModel.employee.organizationId = employeeModel.organizationTrees.get(0).entity.id;
                    }
                    EmployeePojo pojo = convertEmployee(employeeModel.employee);
                    RestResult result = createEmployee(pojo);
                    if (result.getCode() == SUCCESS.code) {
                        CreateEmployeeResult createEmployeeResult = (CreateEmployeeResult) result.getResult();
                        employeeModel.employee.employeeId = createEmployeeResult.employeeId;
                        if (employeeModel.organizationTrees.size() > 1) {
                            List<Integer> oids = new ArrayList<>();
                            employeeModel.organizationTrees.forEach(tree -> oids.add(tree.entity.id));
                            moveEmployee(createEmployeeResult.employeeId, oids);
                        }
                        // 保存密码到第二个数据源（im-app_server数据库）
                        if (!StringUtils.isNullOrEmpty(employeeModel.password)) {
                            saveUserPassword(createEmployeeResult.employeeId, employeeModel.password);
                        }
                        successCount.incrementAndGet();
                    } else {
                        LOG.warn("Import employee failed: {}, result: {}", employeeModel.employee.name, result);
                        failCount.incrementAndGet();
                        if (job != null) {
                            String reason = result.getResult() != null ? result.getResult().toString() : result.getMessage();
                            job.addFailDetail(employeeModel.employee.name + "（" + employeeModel.employee.mobile + "）：" + reason);
                        }
                    }
                } catch (Exception e) {
                    LOG.error("Import employee failed: {}, error: {}", employeeModel.employee.name, e.getMessage(), e);
                    failCount.incrementAndGet();
                    if (job != null) {
                        job.addFailDetail(employeeModel.employee.name + "（" + employeeModel.employee.mobile + "）：" + e.getMessage());
                    }
                } finally {
                    if (job != null) {
                        int c = current.get();
                        if (c % 5 == 0 || c == total) {
                            job.updateProgress(departmentOffset + c, successCount.get(), failCount.get());
                        }
                    }
                }
            });
            futures.add(future);
        }

        for (Future<?> future : futures) {
            future.get();
        }
        executor.shutdown();
        if (job != null) {
            job.updateProgress(departmentOffset + total, successCount.get(), failCount.get());
        }
        LOG.info("Import employees finished, total: {}, success: {}, fail: {}", total, successCount.get(), failCount.get());
    }

    private void saveUserPassword(String userId, String password) throws Exception {
        if (userPasswordRepository == null) {
            LOG.warn("Secondary datasource not configured, skip saving password for user: {}", userId);
            return;
        }
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-1");
        digest.reset();
        String salt = java.util.UUID.randomUUID().toString();
        digest.update(salt.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] hashed = digest.digest(password.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String hashedPwd = java.util.Base64.getEncoder().encodeToString(hashed);
        
        UserPassword up = new UserPassword(userId, hashedPwd, salt);
        userPasswordRepository.save(up);
    }

    @Override
    public RestResult updateEmployeePassword(String employeeId, String password) throws Exception {
        return employeeDomainService.updatePassword(employeeId, password);
    }

    @Override
    public RestResult resetAll() {
        LOG.info("Service: resetAll - clearing all business data");
        scopeService.requireSuperAdmin();
        try {
            employmentDeptRepository.deleteAll();
            employmentRepository.deleteAll();
            relationshipEntityRepository.deleteAll();
            executiveRepository.deleteAll();
            employeeEntityRepository.deleteAll();
            organizationEntityRepository.deleteAll();
            organizationTreeCache.invalidate();
            touchOrganizationVersion();
            LOG.info("All business data cleared successfully");
            return RestResult.ok(null);
        } catch (Exception e) {
            LOG.error("Reset all failed: {}", e.getMessage(), e);
            throw e;
        }
    }

    @Override
    public void recordOpLog(String operation, String value, boolean success) {
        recordOpLog(getUserId(), operation, value, success);
    }

    @Override
    public void recordOpLog(String userId, String operation, String value, boolean success) {
        recordOpLog(userId, operation, value, success, 0, null, null);
    }

    @Override
    public void recordOpLog(String userId, String operation, String value, boolean success,
                            int companyId, String targetType, String targetId) {
        try {
            OperationLogEntity logEntity = new OperationLogEntity();
            logEntity.userId = userId;
            logEntity.operation = operation;
            logEntity.operationDesc = value;
            logEntity.result = success ? 0 : 1;
            logEntity.timestamp = System.currentTimeMillis();
            logEntity.companyId = companyId;
            logEntity.targetType = targetType;
            logEntity.targetId = targetId;
            operationLogEntityRepository.save(logEntity);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private OperationLogPojo convertOperationLog(OperationLogEntity entity) {
        OperationLogPojo pojo = new OperationLogPojo();
        pojo.id = entity.id;
        pojo.operation = entity.operation;
        pojo.userId = entity.userId;
        pojo.timestamp = entity.timestamp;
        pojo.value = entity.operationDesc;
        pojo.result = entity.result;
        return pojo;
    }

    @Override
    public RestResult getLogs(int page, int count) {
        ScopeContext scope = scopeService.requireAdminScope();
        Pageable pageable = PageRequest.of(page, count);
        long since = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000;
        Page<OperationLogEntity> logEntityPage;
        if (scope.isPlatformAdmin()) {
            logEntityPage = operationLogEntityRepository.getLogsByPages(since, pageable);
        } else {
            Set<Integer> companies = new HashSet<>(scope.getVisibleCompanyIds());
            companies.add(0);
            logEntityPage = operationLogEntityRepository.getLogsByPagesAndCompanies(since, companies, pageable);
        }
        PageResponse<OperationLogPojo> response = new PageResponse<>();
        response.totalPages = logEntityPage.getTotalPages();
        response.totalCount = (int) logEntityPage.getTotalElements();
        response.currentPage = page;
        response.contents = new ArrayList<>();
        logEntityPage.getContent().forEach(entity -> response.contents.add(convertOperationLog(entity)));
        return RestResult.ok(response);
    }

    @Override
    public RestResult clearOperationLogs() {
        scopeService.requireSuperAdmin();
        try {
            operationLogEntityRepository.deleteAll();
            recordOpLog("清空日志", "清空了所有操作日志", true);
            return RestResult.ok(null);
        } catch (Exception e) {
            LOG.error("Clear operation logs failed: {}", e.getMessage(), e);
            return RestResult.error(ERROR_SERVER_ERROR);
        }
    }

    private String getStringValue(Cell cell) {
        if(cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            return (long) cell.getNumericCellValue() + "";
        }
        return cell.getStringCellValue().trim();
    }

    private List<OrganizationEntity> getAncestorOrganization(int organizationId) throws Exception {
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(organizationId);
        if (!optional.isPresent()) {
            throw new OrganizationNoExistException();
        }

        List<OrganizationEntity> result = new ArrayList<>();
        OrganizationEntity organizationEntity = optional.get();
        while (organizationEntity.parentId > 0) {
            optional = organizationEntityRepository.findById(organizationEntity.parentId);
            if (!optional.isPresent()) {
                throw new OrganizationDataCorruptionException();
            }
            organizationEntity = optional.get();
            result.add(0, organizationEntity);
        }

        return result;
    }

    private int getOrganizationDepth(int organizationId) throws Exception {
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(organizationId);
        if (!optional.isPresent()) {
            throw new OrganizationNoExistException();
        }

        int depth = 0;
        OrganizationEntity organizationEntity = optional.get();
        while (organizationEntity.parentId > 0) {
            optional = organizationEntityRepository.findById(organizationEntity.parentId);
            if (!optional.isPresent()) {
                throw new OrganizationDataCorruptionException();
            }
            organizationEntity = optional.get();
            depth++;
        }

        return depth;
    }

    private void updateOrganizationMemberCount(int organizationId) {
        organizationEntityRepository.updateOrganizationMemberCount(organizationId);
    }

    private void addEmployeeToOrganization(OrganizationEntity organizationEntity, String employeeId) throws Exception {
        LOG.debug("Add employee to organization, employeeId: {}, orgId: {}", employeeId, organizationEntity.id);
        RelationshipID relationshipID = new RelationshipID();
        relationshipID.organizationId = organizationEntity.id;
        relationshipID.employeeId = employeeId;
        if (relationshipEntityRepository.findById(relationshipID).isPresent()) {
            LOG.debug("Employee already in organization, employeeId: {}, orgId: {}", employeeId, organizationEntity.id);
            return;
        }

        List<OrganizationEntity> organizationEntities = getAncestorOrganization(organizationEntity.id);
        organizationEntities.add(organizationEntity);
        RelationshipEntity relationship = new RelationshipEntity();
        relationship.employeeId = employeeId;
        //保存员工关系
        int parentOrgId = 0;
        for (int i = 0; i < organizationEntities.size(); i++) {
            OrganizationEntity orgEntity = organizationEntities.get(i);
            relationship.organizationId = orgEntity.id;
            relationship.depth = i;
            relationship.parentOrganizationId = parentOrgId;
            relationship.bottom = (orgEntity.id == organizationEntity.id);
            relationship.createDt = System.currentTimeMillis();
            relationship.updateDt = relationship.createDt;
            try {
                relationshipEntityRepository.save(relationship);
            } catch (Exception e) {
                // 关系重复时，忽略，比如一个员工在同级的两个子部门时，在父部门的关系就会重复
            }
            parentOrgId = orgEntity.id;
        }

        for (OrganizationEntity organization : organizationEntities) {
            //检查是否存在群组，如果存在加入群组中
            if (!StringUtils.isNullOrEmpty(organization.groupId)) {
                addGroup(organization.groupId, organization.managerId, Arrays.asList(employeeId));
            }
            //更新组织成员数
            updateOrganizationMemberCount(organization.id);
        }
    }

    // ------------------------------------------------------------------ 多公司 / 范围辅助

    private boolean canReadEmployee(ReadScope scope, String employeeId) {
        if (scope.isAll()) {
            return true;
        }
        for (EmploymentDeptEntity dept : employmentDeptRepository
                .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE)) {
            if (scope.canReadOrgMembers(dept.departmentId)) {
                return true;
            }
        }
        return false;
    }

    private ScopeContext adminScopeOrNull() {
        try {
            if (scopeService.principalType() == cn.wildfirechat.org.scope.ScopeService.PrincipalType.ADMIN) {
                return scopeService.requireAdminScope();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private PageResponse<EmployeePojo> emptyEmployeePage(int page) {
        PageResponse<EmployeePojo> response = new PageResponse<>();
        response.totalPages = 0;
        response.totalCount = 0;
        response.currentPage = page;
        response.contents = new ArrayList<>();
        return response;
    }

    private void touchOrganizationVersion() {
        systemConfigService.bumpOrgVersion();
    }

    /**
     * 导入两阶段：整文件预检（汇总全部错误，零错误才继续） -> 权限/范围复检 -> 执行。
     * 预检失败不产生任何业务数据副作用，错误明细落 t_import_job_error。
     */
    private RestResult runImportTwoPhase(File tempFile, ImportJob job, ScopeContext importScope, String operatorId) {
        LOG.info("import precheck start, job: {}", job.getJobId());
        cn.wildfirechat.org.importer.PrecheckResult precheck = importPrecheck.validate(tempFile, importScope);
        saveImportErrors(job.getJobId(), precheck.errors);
        job.setTotal(precheck.totalRows);
        job.setFailCount(precheck.totalErrorCount);
        job.setSuccessCount(0);
        job.updateProgress(0, 0, precheck.totalErrorCount);
        syncJobToDb(job);
        if (precheck.hasErrors()) {
            String message = "预检未通过，共 " + precheck.totalErrorCount + " 条错误"
                    + (precheck.truncated
                    ? "（明细仅保存前 " + precheck.maxErrorDetails + " 条）" : "")
                    + "，本次未导入任何数据";
            LOG.warn("import precheck failed, job: {}, totalErrors: {}, savedDetails: {}",
                    job.getJobId(), precheck.totalErrorCount, precheck.errors.size());
            return RestResult.result(ERROR_INVALID_PARAMETER, message);
        }

        // 执行前复检：管理员状态与管理范围可能已变化
        if (operatorId == null) {
            return RestResult.result(ERROR_NOT_LOGIN, "执行前复检失败：任务缺少操作管理员");
        }
        Optional<User> operator = userRepository.findByAccount(operatorId);
        if (!operator.isPresent() || !operator.get().isEnabled()) {
            return RestResult.result(ERROR_ACCOUNT_DISABLED, "执行前复检失败：操作管理员已被停用或删除");
        }
        ScopeContext freshScope = scopeService.adminScope(operator.get());
        if (!freshScope.isPlatformAdmin() && freshScope.getManagedOrgIds().isEmpty()) {
            return RestResult.result(ERROR_NO_RIGHT, "执行前复检失败：管理范围已被收回");
        }
        cn.wildfirechat.org.importer.PrecheckResult recheck = importPrecheck.validate(tempFile, freshScope);
        if (recheck.hasErrors()) {
            saveImportErrors(job.getJobId(), recheck.errors);
            job.setFailCount(recheck.totalErrorCount);
            syncJobToDb(job);
            return RestResult.result(ERROR_NO_RIGHT,
                    "执行前复检未通过（权限或数据已变化），共 " + recheck.totalErrorCount
                            + " 条错误，本次未导入任何数据");
        }
        job.setTotal(recheck.rows.size());
        job.setFailCount(0);
        job.setErrorMessage(null);
        syncJobToDb(job);

        ScopeService.setThreadScope(freshScope);
        importPlanExecutor.execute(recheck, job, freshScope);
        return RestResult.ok(null);
    }

    private void saveImportErrors(String jobId, List<cn.wildfirechat.org.importer.ImportError> errors) {
        try {
            importJobErrorRepository.deleteByJobId(jobId);
            if (errors == null || errors.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            List<ImportJobErrorEntity> entities = new ArrayList<>(errors.size());
            for (cn.wildfirechat.org.importer.ImportError error : errors) {
                ImportJobErrorEntity entity = new ImportJobErrorEntity();
                entity.jobId = jobId;
                entity.rowNo = error.rowNo;
                entity.columnName = error.column;
                entity.reason = error.reason;
                entity.createDt = now;
                entities.add(entity);
            }
            importJobErrorRepository.saveAll(entities);
        } catch (Exception e) {
            LOG.error("save import errors failed, job: {}, error: {}", jobId, e.getMessage(), e);
        }
    }

    @Override
    public RestResult queryImportJobErrors(String jobId, int page, int count) {
        if (page < 0) {
            page = 0;
        }
        if (count <= 0 || count > 200) {
            count = 100;
        }
        Optional<ImportJobEntity> optional = importJobRepository.findById(jobId);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        ScopeContext scope = scopeService.requireAdminScope();
        if (!scope.isPlatformAdmin()) {
            String current = scopeService.currentAccount();
            if (optional.get().operatorAccount == null || !optional.get().operatorAccount.equals(current)) {
                return RestResult.error(ERROR_NO_RIGHT);
            }
        }
        Page<ImportJobErrorEntity> errorPage = importJobErrorRepository
                .findByJobIdOrderByRowNoAscIdAsc(jobId, PageRequest.of(page, count));
        PageResponse<ImportJobErrorPojo> response = new PageResponse<>();
        response.totalCount = (int) errorPage.getTotalElements();
        response.totalPages = errorPage.getTotalPages();
        response.currentPage = page;
        response.contents = new ArrayList<>();
        errorPage.getContent().forEach(entity -> {
            ImportJobErrorPojo pojo = new ImportJobErrorPojo();
            pojo.rowNo = entity.rowNo;
            pojo.column = entity.columnName;
            pojo.reason = entity.reason;
            response.contents.add(pojo);
        });
        return RestResult.ok(response);
    }

    /** 导入范围校验：普通管理员不能创建根公司和范围外组织；所有写入必须落在管理范围内 */
    private String validateImportScope(List<OrganizationTree> trees, ScopeContext scope) {
        for (OrganizationTree tree : trees) {
            String error = validateImportNode(tree, scope, true);
            if (error != null) {
                return error;
            }
        }
        return null;
    }

    private String validateImportNode(OrganizationTree tree, ScopeContext scope, boolean parentManageable) {
        OrganizationEntity entity = tree.entity;
        boolean manageable;
        if (entity.id > 0) {
            manageable = scope.isPlatformAdmin() || scope.canManageOrg(entity.id);
            if (!manageable) {
                return "组织「" + entity.name + "」不在管理范围内，本次未导入任何数据";
            }
        } else if (tree.parent == null) {
            if (!scope.isPlatformAdmin()) {
                return "普通管理员不能通过导入创建公司（「" + entity.name + "」），本次未导入任何数据";
            }
            manageable = true;
        } else {
            if (!parentManageable) {
                return "无权在「" + tree.parent.entity.name + "」下创建部门「" + entity.name + "」，本次未导入任何数据";
            }
            manageable = true;
        }
        for (OrganizationTree child : tree.nodes) {
            String error = validateImportNode(child, scope, manageable);
            if (error != null) {
                return error;
            }
        }
        return null;
    }

    private boolean isDepartmentMember(String employeeId, int departmentId) {
        if (StringUtils.isNullOrEmpty(employeeId)) {
            return false;
        }
        Optional<EmploymentDeptEntity> dept = employmentDeptRepository
                .findById(new EmploymentDeptId(employeeId, departmentId));
        return dept.isPresent() && dept.get().status == EmploymentDeptEntity.STATUS_ACTIVE;
    }

    @Override
    public int companyIdOf(int organizationId) {
        return organizationTreeCache.companyOf(organizationId);
    }

    @Override
    public RestResult leaveCompany(String employeeId, int companyId) throws Exception {
        return employeeDomainService.leaveCompany(employeeId, companyId);
    }

    @Override
    public RestResult removeFromDepartment(String employeeId, int departmentId) {
        return employeeDomainService.removeFromDepartment(employeeId, departmentId);
    }

    @Override
    public RestResult transferCompany(String employeeId, int fromCompanyId, int toCompanyId,
                                      int toDepartmentId, EmployeePojo employeeInfo) throws Exception {
        return employeeDomainService.transferCompany(employeeId, fromCompanyId, toCompanyId, toDepartmentId, employeeInfo);
    }


    // ------------------------------------------------------------------ 删除组织检查 / 未分配员工

    @Override
    public RestResult queryOrganizationDeleteInfo(int id) {
        Optional<OrganizationEntity> optional = organizationEntityRepository.findById(id);
        if (!optional.isPresent()) {
            return RestResult.error(ERROR_NOT_EXIST);
        }
        OrganizationEntity organization = optional.get();
        ScopeContext scope = scopeService.requireAdminScope();
        User operator = scopeService.currentAdmin();

        List<OrganizationEntity> children = organizationEntityRepository.findAllByParentId(id);
        List<String> members = relationshipEntityRepository.getOrganizationMembers(id);
        boolean isCompany = organization.parentId == 0;
        boolean superAdmin = operator != null && operator.isSuperAdmin();

        OrganizationDeleteInfoPojo info = new OrganizationDeleteInfoPojo();
        info.id = id;
        info.name = organization.name;
        info.isCompany = isCompany;
        info.parentId = organization.parentId;
        info.childCount = children.size();
        info.employeeCount = members.size();
        if (organization.parentId > 0) {
            organizationEntityRepository.findById(organization.parentId)
                    .ifPresent(parent -> info.parentName = parent.name);
        }

        if (scope.isReadOnly()) {
            info.canDelete = false;
            info.message = "只读管理员不能删除组织";
            return RestResult.ok(info);
        }
        if (!isCompany && !scope.canManageOrg(id)) {
            info.canDelete = false;
            info.message = "没有权限删除该部门";
            return RestResult.ok(info);
        }
        if (info.childCount > 0) {
            info.canDelete = false;
            info.message = "该组织下还有 " + info.childCount + " 个下级部门，请先删除下级部门";
            return RestResult.ok(info);
        }
        if (isCompany) {
            if (!superAdmin) {
                info.canDelete = false;
                info.message = "只有超级管理员可以删除公司";
            } else if (info.employeeCount > 0) {
                info.canDelete = false;
                info.message = "公司下还有 " + info.employeeCount + " 名员工，不能删除；请先移出、调岗或删除员工";
            } else if (!adminScopeRepository.findByOrganizationId(id).isEmpty()) {
                info.canDelete = false;
                info.message = "公司仍被管理员授权引用，请先收回授权";
            } else {
                info.canDelete = true;
                info.message = "确定删除公司「" + organization.name + "」吗？";
            }
            return RestResult.ok(info);
        }

        // 普通部门：有员工时允许删除，但员工去向必须说明清楚：
        //   - 本公司没有其它部门的员工 → 移动到上级部门；
        //   - 本公司还有其它部门的员工 → 仅移出本部门，保留其它部门任职。
        if (info.employeeCount == 0) {
            info.canDelete = true;
            info.message = "确定删除部门「" + organization.name + "」吗？";
            return RestResult.ok(info);
        }

        int companyId = organizationTreeCache.companyOf(id);
        for (String employeeId : members) {
            boolean sameCompanyOtherDepartment = false;
            for (EmploymentDeptEntity dept : employmentDeptRepository
                    .findByEmployeeIdAndStatus(employeeId, EmploymentDeptEntity.STATUS_ACTIVE)) {
                if (dept.departmentId != id && dept.companyId == companyId) {
                    sameCompanyOtherDepartment = true;
                    break;
                }
            }
            if (sameCompanyOtherDepartment) {
                info.keepOtherDepartmentCount++;
            } else {
                info.moveToParentCount++;
            }
        }

        int parentDepartmentId = organization.parentId;
        if (info.moveToParentCount > 0 && !scope.isPlatformAdmin()
                && !scope.canManageOrg(parentDepartmentId)) {
            info.canDelete = false;
            info.message = "该部门下 " + info.moveToParentCount
                    + " 名员工需要移动到上级部门，但上级部门不在您的管理范围；请先调整员工任职或由超级管理员删除";
            return RestResult.ok(info);
        }

        if (info.moveToParentCount > 0 && info.keepOtherDepartmentCount == 0) {
            info.canDelete = true;
            info.message = "该部门下 " + info.moveToParentCount + " 名员工将移动到上级部门「"
                    + (info.parentName == null ? "" : info.parentName) + "」，是否继续？";
        } else if (info.moveToParentCount == 0) {
            info.canDelete = true;
            info.message = "该部门下 " + info.keepOtherDepartmentCount
                    + " 名员工同时属于本公司其它部门，删除后仅移出本部门（保留其它部门任职），是否继续？";
        } else {
            info.canDelete = true;
            info.message = "该部门下共 " + info.employeeCount + " 名员工：其中 " + info.moveToParentCount
                    + " 名将移动到上级部门「" + (info.parentName == null ? "" : info.parentName) + "」；另外 "
                    + info.keepOtherDepartmentCount + " 名同时属于本公司其它部门，仅移出本部门（保留其它部门任职），是否继续？";
        }
        return RestResult.ok(info);
    }

    @Override
    public RestResult queryUnassignedEmployees(int page, int count) {
        if (page < 0) {
            page = 0;
        }
        if (count <= 0 || count > 200) {
            count = 20;
        }
        Page<EmployeeEntity> entityPage = employeeEntityRepository
                .findUnassignedEmployees(PageRequest.of(page, count));
        PageResponse<EmployeePojo> response = new PageResponse<>();
        response.totalCount = (int) entityPage.getTotalElements();
        response.totalPages = entityPage.getTotalPages();
        response.currentPage = page;
        response.contents = new ArrayList<>();
        for (EmployeeEntity employee : entityPage.getContent()) {
            response.contents.add(convertEmployee(employee));
        }
        return RestResult.ok(response);
    }

    /** 兜底清理指向已删除组织的悬挂关系（历史数据或异常删除后） */
    private void cleanupDanglingRelationships() {
        try {
            List<RelationshipEntity> dangling = relationshipEntityRepository.findDanglingRelationships();
            if (dangling != null && !dangling.isEmpty()) {
                relationshipEntityRepository.deleteAll(dangling);
                LOG.warn("cleaned {} dangling relationships", dangling.size());
            }
        } catch (Exception e) {
            LOG.warn("cleanup dangling relationships failed: {}", e.getMessage());
        }
    }


    private boolean hasActiveDepartment(String employeeId, int companyId) {
        return !employmentDeptRepository
                .findByEmployeeIdAndCompanyIdAndStatus(employeeId, companyId, EmploymentDeptEntity.STATUS_ACTIVE)
                .isEmpty();
    }

}
