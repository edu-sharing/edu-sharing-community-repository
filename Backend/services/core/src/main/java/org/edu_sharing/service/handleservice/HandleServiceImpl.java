package org.edu_sharing.service.handleservice;

import lombok.extern.slf4j.Slf4j;
import net.handle.api.HSAdapter;
import net.handle.api.HSAdapterFactory;
import net.handle.hdllib.*;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.namespace.QName;
import org.apache.commons.lang.StringUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.ibatis.session.SqlSession;
import org.edu_sharing.alfresco.service.ConnectionDBAlfresco;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.spring.scope.refresh.RefreshScopeRefreshedEvent;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.Serializable;
import java.security.PrivateKey;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
public class HandleServiceImpl implements HandleService {


    private final BeanFactory beanFactory;
    private final Integer idIndex = 300;

    private HandleConfig handleConfig;


    @Override
    public boolean available() {
        try {
            handleServiceAvailable();
            return true;
        } catch (Exception e) {
            log.info(e.getMessage(), e);
            return false;
        }
    }

    @Override
    public String generateId() throws Exception {
        return this.generateHandle();
    }

    @Override
    public String create(String handleId, String nodeId, Map<QName, Serializable> properties) throws Exception {
        return createHandle(handleId, getDefautValues(getContentLink(properties)));
    }

    @Override
    public String update(String handleId, String nodeId, Map<QName, Serializable> properties) throws Exception {
        return updateHandle(handleId, getDefautValues(getContentLink(properties)));
    }

    @Override
    public String delete(String handleId, String nodeId) throws Exception {
        //not implemented
        return "";
    }

    @Override
    public String getHandleIdProperty() {
        return CCConstants.CCM_PROP_PUBLISHED_HANDLE_ID;
    }

    public HandleServiceImpl(BeanFactory beanFactory) throws HandleServiceNotConfiguredException {
        this.beanFactory = beanFactory;
        this.handleConfig = beanFactory.getBean(HandleConfig.class);
        loadConfig();
    }

    public String getId() {
        if(!handleConfig.isEnabled()){
            return null;
        }
        return "0.NA/" + handleConfig.getPrefix();
    }

    @EventListener
    public void onRefreshScopeRefreshed(RefreshScopeRefreshedEvent event) {
        loadConfig();
    }

    private void loadConfig() {
        try {
            HandleConfig handleConfig = beanFactory.getBean(HandleConfig.class);
            if(handleConfig.isEnabled()){
                Objects.requireNonNull(handleConfig.getPrefix(),"repository.handleservice.prefix not set");
                Objects.requireNonNull(handleConfig.getRepoid(), "repository.handleservice.repoid not set");
                Objects.requireNonNull(handleConfig.getPrivkey(),"repository.handleservice.privkey not set");
            }
            if(StringUtils.isNotBlank(handleConfig.getConfigDir())) {
                System.setProperty("net.handle.configDir", handleConfig.getConfigDir());
            }else {
                System.clearProperty("net.handle.configDir");
            }
            this.handleConfig = handleConfig;
        } catch (Throwable t) {
            log.error("Could not initialize handle service properly cause of error in config, please check config for \"repository.handleservice\"", t);
        }
        if (this.handleConfig != null && this.handleConfig.isEnabled()) {
            try {
                ensureHandleTable();
            } catch (Throwable t) {
                log.error("Could not create table " + HANDLE_TABLE + " for the handle service", t);
            }
        }
    }


    public HandleValue[] getHandleValues(String handle, String[] values) {
        try {
            HSAdapter adapter = HSAdapterFactory.newInstance(getId(), idIndex, getPrivateKeyBytes(), null);
            return adapter.resolveHandle(handle, values, null);

        } catch (HandleException | IOException e) {
            // TODO Auto-generated catch block
            log.error(e.getMessage(), e);
        }


        return null;
    }

    public void handleServiceAvailable() throws HandleException, IOException {
        HSAdapterFactory.newInstance(getId(), idIndex, getPrivateKeyBytes(), null);
    }

    public String createHandle(String handle, final HandleValue[] values) throws Exception {
        HSAdapter adapter = HSAdapterFactory.newInstance(getId(), idIndex, getPrivateKeyBytes(), null);
        adapter.createHandle(handle, values);
        return handle;
    }

    public String updateHandle(String handle, final HandleValue[] values) throws Exception {
        HSAdapter adapter = HSAdapterFactory.newInstance(getId(), idIndex, getPrivateKeyBytes(), null);
        adapter.updateHandleValues(handle, values);
        return handle;
    }


    public void deleteHandle(String handle) throws Exception {
        HSAdapter adapter = HSAdapterFactory.newInstance(getId(), idIndex, getPrivateKeyBytes(), null);
        adapter.deleteHandle(handle);
    }


    public AuthenticationInfo getAuthenticationInfo(String id, Integer idIndex) {
        PrivateKey privKey = loadPrivateKeyFromFile();
        if (privKey == null) {
            return null;
        }
        return new PublicKeyAuthenticationInfo(Util.encodeString(id), idIndex, privKey);
    }

    private PrivateKey loadPrivateKeyFromFile() {

        try {

            return Util.getPrivateKeyFromBytes(getPrivateKeyBytes(), 0);

        } catch (Exception e) {
            log.error(e.getMessage(), e);

            return null;
        }
    }

    byte[] getPrivateKeyBytes() throws IOException {

        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try (FileInputStream fin = new FileInputStream(handleConfig.getPrivkey())) {
            int r;
            while ((r = fin.read(buf)) >= 0)
                bout.write(buf, 0, r);
        }
        buf = bout.toByteArray();
        return buf;
    }


//    public static void main(String[] args) {
//
//        String handleId = RandomStringUtils.randomAlphabetic(HANDLE_ID_LENGTH);
//        System.out.println(handleId);
//        if (true) return;
//        HandleServiceImpl main;
//        try {
//            main = new HandleServiceImpl();
//
//            HandleValue[] hvs = main.getHandleValues(handleConfig.getPrefix() + "/901-LEO-ORG",
//                    new String[]{new String(Common.STD_TYPE_EMAIL), new String(Common.STD_TYPE_URL)});
//
//            for (HandleValue hv : hvs) {
//                System.out.println(hv.getDataAsString() + " " + hv.getIndex());
//            }
//
//            HandleValue hv = new HandleValue(1, Common.STD_TYPE_URL, "https://google.de".getBytes());
//
//            main.createHandle(handleConfig.getPrefix() + "/905-google", new HandleValue[]{hv});
//
//        } catch (HandleServiceNotConfiguredException e1) {
//            // TODO Auto-generated catch block
//            e1.printStackTrace();
//        } catch (Exception e) {
//            // TODO Auto-generated catch block
//            e.printStackTrace();
//        }
//
//    }

    @Override
    public boolean enabled() {
        return handleConfig.isEnabled();
    }

    public String generateHandle() throws SQLException {

        String id = HandleServiceImpl.generateUniqueHandleId();
        return handleConfig.getPrefix() + "/" + handleConfig.getRepoid() + id;
    }

    public HandleValue[] getDefautValues(String url) {
        HandleValue hvUrl = new HandleValue(1, Common.STD_TYPE_URL, url.getBytes());

        String mail = handleConfig.getEmail();
        mail = (mail == null) ? "info@edu-sharing.com" : mail;

        HandleValue hvMail = new HandleValue(2, Common.STD_TYPE_EMAIL, mail.getBytes());
        HandleValue hvAdmin = new HandleValue();
        hvAdmin.setIndex(100);
        hvAdmin.setType(Common.ADMIN_TYPE);
        hvAdmin.setData(Encoder.encodeAdminRecord(new AdminRecord(Util.encodeString(getId()), 200,
                true, // addHandle
                true, // deleteHandle
                false, // addNA
                false, // deleteNA
                true, // readValue
                true, // modifyValue
                true, // removeValue
                true, // addValue
                true, // modifyAdmin
                true, // removeAdmin
                true, // addAdmin
                false  // listHandles
        )));

        return new HandleValue[]{hvUrl, hvMail, hvAdmin};
    }


    public static String HANDLE_TABLE = "EDU_HANDLE";

    public static String HANDLE_TABLE_ATT_ID = "ID";

    public static String HANDLE_QUERY_EXISTS = "select " + HANDLE_TABLE_ATT_ID + " from " + HANDLE_TABLE + " where lower(" + HANDLE_TABLE_ATT_ID + ") = lower(?)";

    public static String HANDLE_INSERT = "insert into " + HANDLE_TABLE + " (" + HANDLE_TABLE_ATT_ID + ") VALUES (?)";

    public static String HANDLE_CREATE_TABLE = "create table if not exists " + HANDLE_TABLE + " (" + HANDLE_TABLE_ATT_ID + " varchar(255) UNIQUE)";

    public static int HANDLE_ID_LENGTH = 8;

    private static ServiceRegistry getServiceRegistry() {
        return (ServiceRegistry) AlfAppContextGate.getApplicationContext().getBean(ServiceRegistry.SERVICE_REGISTRY);
    }

    /**
     * creates the table for the reserved handle ids if it does not exist yet (in its own transaction)
     */
    private static void ensureHandleTable() {
        getServiceRegistry().getRetryingTransactionHelper().doInTransaction(() -> {
            try (SqlSession session = new ConnectionDBAlfresco().getSqlSessionFactoryBean().openSession()) {
                session.getConnection().prepareStatement(HANDLE_CREATE_TABLE).execute();
            }
            return null;
        }, false, true);
    }

    /**
     * Reserves a new unique handle id.
     * Runs inside the caller's transaction (e.g. publishCopy), so the reservation is committed or rolled back
     * together with it. Never commit the connection manually here: it belongs to the surrounding Alfresco transaction.
     */
    public static synchronized String generateUniqueHandleId() throws SQLException {
        return getServiceRegistry().getRetryingTransactionHelper().doInTransaction(() -> {
            String handleId = RandomStringUtils.randomAlphabetic(HANDLE_ID_LENGTH);

            while (handleIdExists(handleId)) {
                handleId = RandomStringUtils.randomAlphabetic(HANDLE_ID_LENGTH);
            }

            //handle server does not differentiate upper/lowercase
            handleId = handleId.toUpperCase();

            insertHandleId(handleId);
            return handleId;
        }, false, false);
    }

    private static boolean handleIdExists(String id) throws SQLException {
        try (SqlSession session = new ConnectionDBAlfresco().getSqlSessionFactoryBean().openSession()) {
            PreparedStatement statement = session.getConnection().prepareStatement(HANDLE_QUERY_EXISTS);
            statement.setString(1, id);
            java.sql.ResultSet resultSet = statement.executeQuery();
            if (resultSet.next()) {
                return true;
            } else {
                return false;
            }
        }
    }

    private static void insertHandleId(String id) throws SQLException {
        try (SqlSession session = new ConnectionDBAlfresco().getSqlSessionFactoryBean().openSession()) {

            PreparedStatement statement = session.getConnection().prepareStatement(HANDLE_INSERT);
            statement.setString(1, id);
            statement.executeUpdate();
            // no commit: committed or rolled back together with the surrounding transaction
        }
    }
}



