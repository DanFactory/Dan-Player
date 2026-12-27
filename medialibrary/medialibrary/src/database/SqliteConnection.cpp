/*****************************************************************************
 * Media Library
 *****************************************************************************
 * Copyright (C) 2015-2019 Hugo Beauzée-Luyssen, Videolabs, VideoLAN
 *
 * Authors: Hugo Beauzée-Luyssen <hugo@beauzee.fr>
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation; either version 2.1 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston MA 02110-1301, USA.
 *****************************************************************************/

#if HAVE_CONFIG_H
# include "config.h"
#endif

#include "SqliteConnection.h"

#include "database/SqliteTools.h"

#include <cstring>
#include <cstdint>
#include <string>

#define DEBUG_SQLITE_TRIGGERS 0

namespace medialibrary
{
namespace sqlite
{

/* Dan (2026-12-24): cautare si fara diacritice / cu semne lipite de cuvant. Functia SQL dan_fold_match(titlu, text)
 * compara titlul si textul cautat "curatate": litere mici (latin, chirilic, grec), fara diacritice LATINE, orice semn
 * (liniute, ghilimele, paranteze, simboluri, emoji) = spatiu. Potrivire la inceput de cuvant, ultimul cuvant ca
 * inceput (ca la indexul de cautare). Nu schimba baza: nu e tabel, nu e index, nu se salveaza nimic; cautarea veche
 * ramane, aceasta doar ADAUGA rezultate. */
namespace
{
const char* const DanLatinFold[192] = {
    "a", "a", "a", "a", "a", "a", "ae", "c", "e", "e", "e", "e", "i", "i", "i", "i",  /* U+00C0 */
    "d", "n", "o", "o", "o", "o", "o", " ", "o", "u", "u", "u", "u", "y", "th", "ss",  /* U+00D0 */
    "a", "a", "a", "a", "a", "a", "ae", "c", "e", "e", "e", "e", "i", "i", "i", "i",  /* U+00E0 */
    "d", "n", "o", "o", "o", "o", "o", " ", "o", "u", "u", "u", "u", "y", "th", "y",  /* U+00F0 */
    "a", "a", "a", "a", "a", "a", "c", "c", "c", "c", "c", "c", "c", "c", "d", "d",  /* U+0100 */
    "d", "d", "e", "e", "e", "e", "e", "e", "e", "e", "e", "e", "g", "g", "g", "g",  /* U+0110 */
    "g", "g", "g", "g", "h", "h", "h", "h", "i", "i", "i", "i", "i", "i", "i", "i",  /* U+0120 */
    "i", "i", "ij", "ij", "j", "j", "k", "k", "k", "l", "l", "l", "l", "l", "l", "l",  /* U+0130 */
    "l", "l", "l", "n", "n", "n", "n", "n", "n", "n", "n", "n", "o", "o", "o", "o",  /* U+0140 */
    "o", "o", "oe", "oe", "r", "r", "r", "r", "r", "r", "s", "s", "s", "s", "s", "s",  /* U+0150 */
    "s", "s", "t", "t", "t", "t", "t", "t", "u", "u", "u", "u", "u", "u", "u", "u",  /* U+0160 */
    "u", "u", "u", "u", "w", "w", "y", "y", "y", "z", "z", "z", "z", "z", "z", "s",  /* U+0170 */
};

bool danIsSeparator( uint32_t cp )
{
    if ( cp < 0x80 )
        return !( ( cp >= '0' && cp <= '9' ) || ( cp >= 'a' && cp <= 'z' ) || ( cp >= 'A' && cp <= 'Z' ) );
    return ( cp < 0xC0 ) ||
           ( cp >= 0x2000 && cp <= 0x2BFF ) ||
           ( cp >= 0x3000 && cp <= 0x303F ) ||
           ( cp >= 0xFE00 && cp <= 0xFE0F ) ||
           ( cp >= 0xFE30 && cp <= 0xFE4F ) ||
           ( cp >= 0xFF01 && cp <= 0xFF0F ) ||
           ( cp >= 0xFF1A && cp <= 0xFF20 ) ||
           ( cp >= 0xFF3B && cp <= 0xFF40 ) ||
           ( cp >= 0xFF5B && cp <= 0xFF65 ) ||
           ( cp >= 0x1F000 && cp <= 0x1FAFF );
}

void danAppendUtf8( std::string& out, uint32_t cp )
{
    if ( cp < 0x80 )
        out += static_cast<char>( cp );
    else if ( cp < 0x800 )
    {
        out += static_cast<char>( 0xC0 | ( cp >> 6 ) );
        out += static_cast<char>( 0x80 | ( cp & 0x3F ) );
    }
    else if ( cp < 0x10000 )
    {
        out += static_cast<char>( 0xE0 | ( cp >> 12 ) );
        out += static_cast<char>( 0x80 | ( ( cp >> 6 ) & 0x3F ) );
        out += static_cast<char>( 0x80 | ( cp & 0x3F ) );
    }
    else
    {
        out += static_cast<char>( 0xF0 | ( cp >> 18 ) );
        out += static_cast<char>( 0x80 | ( ( cp >> 12 ) & 0x3F ) );
        out += static_cast<char>( 0x80 | ( ( cp >> 6 ) & 0x3F ) );
        out += static_cast<char>( 0x80 | ( cp & 0x3F ) );
    }
}

/* Cuvintele textului "curatat", despartite de cate un spatiu, fara spatii la capete. */
std::string danFold( const unsigned char* s, size_t n )
{
    std::string out;
    out.reserve( n );
    bool pendingSpace = false;
    size_t i = 0;
    while ( i < n )
    {
        uint32_t cp;
        size_t len;
        unsigned char c = s[i];
        if ( c < 0x80 ) { cp = c; len = 1; }
        else if ( ( c & 0xE0 ) == 0xC0 && i + 1 < n ) { cp = ( ( c & 0x1F ) << 6 ) | ( s[i+1] & 0x3F ); len = 2; }
        else if ( ( c & 0xF0 ) == 0xE0 && i + 2 < n ) { cp = ( ( c & 0x0F ) << 12 ) | ( ( s[i+1] & 0x3F ) << 6 ) | ( s[i+2] & 0x3F ); len = 3; }
        else if ( ( c & 0xF8 ) == 0xF0 && i + 3 < n ) { cp = ( ( c & 0x07 ) << 18 ) | ( ( s[i+1] & 0x3F ) << 12 ) | ( ( s[i+2] & 0x3F ) << 6 ) | ( s[i+3] & 0x3F ); len = 4; }
        else { cp = 0xFFFD; len = 1; }   /* octet invalid: pastrat ca atare mai jos */

        std::string piece;
        if ( cp == 0xFFFD && len == 1 && c >= 0x80 )
            piece.assign( 1, static_cast<char>( c ) );
        else if ( danIsSeparator( cp ) )
            piece.clear();
        else if ( cp < 0x80 )
            piece.assign( 1, static_cast<char>( ( cp >= 'A' && cp <= 'Z' ) ? cp + 32 : cp ) );
        else if ( cp >= 0xC0 && cp < 0x180 )
            piece = DanLatinFold[cp - 0xC0];
        else if ( cp == 0x218 || cp == 0x219 )
            piece = "s";
        else if ( cp == 0x21A || cp == 0x21B )
            piece = "t";
        else
        {
            uint32_t lc = cp;
            if ( cp >= 0x0400 && cp <= 0x040F ) lc = cp + 0x50;              /* chirilic: Ѐ..Џ */
            else if ( cp >= 0x0410 && cp <= 0x042F ) lc = cp + 0x20;         /* chirilic: А..Я */
            else if ( cp >= 0x0391 && cp <= 0x03A9 && cp != 0x03A2 ) lc = cp + 0x20;   /* grec: Α..Ω */
            danAppendUtf8( piece, lc );
        }

        if ( piece.empty() || piece == " " )
            pendingSpace = true;
        else
        {
            if ( pendingSpace && out.empty() == false )
                out += ' ';
            pendingSpace = false;
            out += piece;
        }
        i += len;
    }
    return out;
}

void danFoldMatch( sqlite3_context* ctx, int argc, sqlite3_value** argv )
{
    if ( argc != 2 || sqlite3_value_type( argv[0] ) == SQLITE_NULL ||
         sqlite3_value_type( argv[1] ) == SQLITE_NULL )
    {
        sqlite3_result_int( ctx, 0 );
        return;
    }
    auto title = sqlite3_value_text( argv[0] );
    auto titleLen = static_cast<size_t>( sqlite3_value_bytes( argv[0] ) );
    auto pattern = sqlite3_value_text( argv[1] );
    auto patternLen = static_cast<size_t>( sqlite3_value_bytes( argv[1] ) );
    if ( title == nullptr || pattern == nullptr )
    {
        sqlite3_result_int( ctx, 0 );
        return;
    }
    auto needle = danFold( pattern, patternLen );
    if ( needle.empty() == true )
    {
        sqlite3_result_int( ctx, 0 );
        return;
    }
    auto haystack = " " + danFold( title, titleLen );
    sqlite3_result_int( ctx, haystack.find( " " + needle ) != std::string::npos ? 1 : 0 );
}
}

thread_local Connection::Handle Connection::Context::m_handle;
thread_local Connection::Context::Type Connection::Context::m_type;

Connection::Connection( const std::string& dbPath )
    : m_dbPath( dbPath )
    , m_readLock( m_contextLock )
    , m_writeLock( m_contextLock )
    , m_priorityLock( m_contextLock )
{
    /* Indirect call to sqlite3_config */
    static SqliteConfigurator config;
}

Connection::~Connection()
{
    sqlite::Statement::FlushStatementCache();
}

Connection::Handle Connection::handle()
{
    /**
     * We need to have a single sqlite connection per thread, but we also need
     * to be able to destroy those when the SqliteConnection wrapper instance
     * gets destroyed (otherwise we can't re-instantiate the media library during
     * the application runtime. That can't work for unit test and can be quite
     * a limitation for the application using the medialib)
     * Being able to refer to all per-thread connection means we can't use
     * thread local directly, however, we need to know if a thread goes away, to
     * avoid re-using an old connection on a new thread with the same id, as this
     * would result in a "Database is locked error"
     * In order to solve this, we use a single map to store all connection,
     * indexed by std::thread::id (well, compat::thread::id). Additionally, in
     * order to know when a thread gets terminated, we store a thread_local
     * object to signal back when a thread returns, and to remove the now
     * unusable connection.
     * Also note that we need to flush any potentially cached compiled statement
     * when a thread gets terminated, as it would become unusable as well.
     *
     * \sa sqlite::Connection::ThreadSpecificConnection::~ThreadSpecificConnection
     * \sa sqlite::Statement::StatementsCache
     */
    std::unique_lock<compat::Mutex> lock( m_connMutex );
    auto it = m_conns.find( compat::this_thread::get_id() );
    if ( it != end( m_conns ) )
        return it->second.get();
    sqlite3* dbConnection;
    auto flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_NOMUTEX;
    if ( m_conns.empty() == true )
        flags |= SQLITE_OPEN_CREATE;
    auto res = sqlite3_open_v2( m_dbPath.c_str(), &dbConnection, flags, nullptr );
    ConnPtr dbConn( dbConnection, &sqlite3_close );
    if ( res != SQLITE_OK )
    {
        int err = sqlite3_system_errno(dbConnection);
        LOG_ERROR( "Failed to connect to database. OS error: ", err );
        errors::mapToException( "<connecting to db>", "", res );
    }
    /*
     * Fetch the absolute path to the database. If for whatever reason we were
     * to change directories during the runtime, we'd end up having a connection
     * to a different database in case the provided path is relative.
     * See #262
     */
    if ( m_conns.empty() == true )
    {
        m_dbPath = sqlite3_db_filename( dbConnection, nullptr );
        LOG_DEBUG( "Fetched absolute database path from sqlite: ", m_dbPath );
    }

    res = sqlite3_extended_result_codes( dbConnection, 1 );
    if ( res != SQLITE_OK )
        errors::mapToException( "<enabling extended errors>", "", res );
    // Don't use public wrapper, they need to be able to call getConn, which
    // would result from a recursive call and a deadlock from here.
    setPragma( dbConnection, "foreign_keys", "1" );
    setPragma( dbConnection, "recursive_triggers", "1" );
#ifdef __ANDROID__
    // https://github.com/mozilla/mentat/issues/505
    // Should solve `Failed to run request <DELETE FROM File WHERE id_file = ?>: disk I/O error(6410)`
    setPragma( dbConnection, "temp_store", "2" );
#endif
#if DEBUG_SQLITE_TRIGGERS
    sqlite3_trace_v2( dbConnection, SQLITE_TRACE_STMT | SQLITE_TRACE_CLOSE,
                      [](unsigned int t, void* , void* p, void* x) {
        if ( t == SQLITE_TRACE_STMT )
        {
            const char* str = static_cast<const char*>( x );
            LOG_DEBUG( "Executed: ", str );
        }
        else if ( t == SQLITE_TRACE_CLOSE )
        {
            LOG_DEBUG( "Connection ", p, " was closed" );
        }
        return 0;
    }, nullptr );
#endif
    m_conns.emplace( compat::this_thread::get_id(), std::move( dbConn ) );
    sqlite3_update_hook( dbConnection, &updateHook, this );
    sqlite3_create_collation_v2( dbConnection, "FILENAME", SQLITE_UTF8, this,
                                 &collateFilename, nullptr );
    /* Dan (2026-12-24): functia de cautare fara diacritice / semne (vezi danFoldMatch) - doar pentru cereri, nu schimba baza */
    sqlite3_create_function_v2( dbConnection, "dan_fold_match", 2,
                                SQLITE_UTF8 | SQLITE_DETERMINISTIC, nullptr,
                                &danFoldMatch, nullptr, nullptr, nullptr );
#if !defined(_WIN32) || defined(__clang__)
    /*
     * Thread local object with destructors don't behave properly when built
     * with g++.
     * See #264
     */
    static thread_local ThreadSpecificConnection tsc( shared_from_this() );
#endif
    return dbConnection;
}

std::unique_ptr<sqlite::Transaction> Connection::newTransaction()
{
    if ( sqlite::Transaction::isInProgress() == false )
        return std::unique_ptr<sqlite::Transaction>{ new sqlite::ActualTransaction( this ) };
    return std::unique_ptr<sqlite::Transaction>{ new sqlite::NoopTransaction() };
}

Connection::ReadContext Connection::acquireReadContext()
{
    assert( Context::isOpened( Context::Type::Read ) == false );
    return ReadContext{ this };
}

Connection::WriteContext Connection::acquireWriteContext()
{
    assert( Context::isOpened( Context::Type::Write ) == false );
    return WriteContext{ this };
}

Connection::PriorityContext Connection::acquirePriorityContext()
{
    assert( Context::isOpened( Context::Type::Read ) == false &&
            Context::isOpened( Context::Type::Write ) == false );
    return PriorityContext{ this };
}

void Connection::setPragma( Connection::Handle conn, const std::string& pragmaName,
                            const std::string& value )
{
    std::string reqBase = std::string{ "PRAGMA " } + pragmaName;
    std::string reqSet = reqBase + " = " + value;

    sqlite::Statement stmt( conn, reqSet );
    stmt.execute();
    if ( stmt.row() != nullptr )
        throw std::runtime_error( "Failed to enable/disable " + pragmaName );

    sqlite::Statement stmtCheck( conn, reqBase );
    stmtCheck.execute();
    auto resultRow = stmtCheck.row();
    std::string resultValue;
    resultRow >> resultValue;
    if( resultValue != value )
        throw std::runtime_error( "PRAGMA " + pragmaName + " value mismatch" );
}

void Connection::setForeignKeyEnabled( bool value )
{
    // Changing this pragma during a transaction is a no-op (silently ignored by
    // sqlite), so ensure we're doing something useful here:
    assert( sqlite::Transaction::isInProgress() == false );
    // Ensure no transaction will be started during the pragma change
    auto ctx = acquireWriteContext();
    setPragma( ctx.handle(), "foreign_keys", value ? "1" : "0" );
}

void Connection::setRecursiveTriggersEnabled( bool value )
{
    // Ensure no request will run while we change this setting
    auto ctx = acquireWriteContext();
    setPragma( ctx.handle(), "recursive_triggers", value == true ? "1" : "0" );
}

void Connection::registerUpdateHook( const std::string& table, Connection::UpdateHookCb cb )
{
    m_hooks.emplace( table, std::move( cb ) );
}

bool Connection::checkSchemaIntegrity()
{
    auto conn = handle();
    std::string req = std::string{ "PRAGMA integrity_check" };

    sqlite::Statement stmt( conn, req );
    stmt.execute();
    auto row = stmt.row();
    if ( row.load<std::string>( 0 ) == "ok" )
    {
        row = stmt.row();
        assert( row == nullptr );
        return true;
    }
    do
    {
        LOG_ERROR( "Error string from integrity_check: ", row.load<std::string>( 0 ) );
        row = stmt.row();
    }
    while ( row != nullptr );
    return false;
}

bool Connection::checkForeignKeysIntegrity()
{
    auto conn = handle();
    std::string req = std::string{ "PRAGMA foreign_key_check" };

    sqlite::Statement stmt( conn, req );
    stmt.execute();
    auto row = stmt.row();
    if ( row == nullptr )
        return true;
    do
    {
        auto table = row.extract<std::string>();
        auto rowid = row.extract<int64_t>();
        auto targetTable = row.extract<std::string>();
        auto idx = row.extract<int64_t>();
        LOG_ERROR( "Foreign Key error: In table ", table, " rowid: ", rowid,
                   " referring to table ", targetTable, " at index ", idx );
        row = stmt.row();
    }
    while ( row != nullptr );
    return false;
}

const std::string&Connection::dbPath() const
{
    return m_dbPath;
}

void Connection::flushAll()
{
    Statement::FlushStatementCache();
    std::unique_lock<compat::Mutex> lock( m_connMutex );
    m_conns.clear();
}

std::shared_ptr<Connection> Connection::connect( const std::string& dbPath )
{
    // Use a wrapper to allow make_shared to use the private Connection ctor
    struct SqliteConnectionWrapper : public Connection
    {
        explicit SqliteConnectionWrapper( const std::string& p ) : Connection( p ) {}
    };
    return std::make_shared<SqliteConnectionWrapper>( dbPath );
}

void Connection::updateHook( void* data, int reason, const char*,
                             const char* table, sqlite_int64 rowId )
{
    const auto self = reinterpret_cast<Connection*>( data );
    auto it = self->m_hooks.find( table );
    if ( it == end( self->m_hooks ) )
        return;
    switch ( reason )
    {
    case SQLITE_INSERT:
        it->second( HookReason::Insert, rowId );
        break;
    case SQLITE_UPDATE:
        it->second( HookReason::Update, rowId );
        break;
    case SQLITE_DELETE:
        it->second( HookReason::Delete, rowId );
        break;
    }
}

int Connection::collateFilename( void*, int lhsSize, const void* lhs,
                                 int rhsSize, const void* rhs )
{
    /* The strings are NOT null terminated */
    auto str1 = static_cast<const char*>( lhs );
    auto str2 = static_cast<const char*>( rhs );
    auto size = std::min( lhsSize, rhsSize );
    if ( size == 0 )
        return lhsSize - rhsSize;
    if ( lhsSize == 0 || isdigit( *str1 ) == false ||
         rhsSize == 0 || isdigit( *str2 ) == false )
        return sqlite3_strnicmp( str1, str2, size );
    auto strtolAdvance = []( const char*& str, int& size ) {
        auto res = 0;
        while ( size > 0 && std::isdigit( *str ) )
        {
            res *= 10;
            res += (*str - '0');
            --size;
            ++str;
        }
        return res;
    };
    auto num1 = strtolAdvance( str1, lhsSize );
    auto num2 = strtolAdvance( str2, rhsSize );
    if ( num1 != num2 )
        return num1 - num2;
    size = std::min( lhsSize, rhsSize );
    return sqlite3_strnicmp( str1, str2, size );
}

#if DEBUG_SQLITE_TRIGGERS
namespace
{
void logCallback( void*, int c, const char *str )
{
    LOG_DEBUG( "Sqlite error; code: ", c, " msg: ", str);
}
}
#endif

Connection::WeakDbContext::WeakDbContext( Connection* conn )
    : m_conn( conn )
    , m_fkeyCtx( m_conn )
{
    m_conn->setRecursiveTriggersEnabled( false );
}

Connection::WeakDbContext::~WeakDbContext()
{
    m_conn->setRecursiveTriggersEnabled( true );
}

Connection::ThreadSpecificConnection::ThreadSpecificConnection(
        std::shared_ptr<Connection> conn )
    : m_weakConnection( std::move( conn ) )
{
}

Connection::ThreadSpecificConnection::~ThreadSpecificConnection()
{
    auto conn =  m_weakConnection.lock();
    if ( conn == nullptr )
        return;
    std::unique_lock<compat::Mutex> lock( conn->m_connMutex );
    auto it = conn->m_conns.find( compat::this_thread::get_id() );
    if ( it != end( conn->m_conns ) )
    {
        // Ensure those cached statements will not be used if another thread
        // with the same ID gets created
        sqlite::Statement::FlushConnectionStatementCache( it->second.get() );
        // And ensure we won't use the same connection if a thread with the same
        // ID gets used in the future.
        conn->m_conns.erase( it );
    }
}

Connection::SqliteConfigurator::SqliteConfigurator()
{
    if ( sqlite3_threadsafe() == 0 )
        throw std::runtime_error( "SQLite isn't built with threadsafe mode" );
    if ( sqlite3_config( SQLITE_CONFIG_MULTITHREAD ) == SQLITE_ERROR )
        throw std::runtime_error( "Failed to enable sqlite multithreaded mode" );
#if DEBUG_SQLITE_TRIGGERS
    sqlite3_config( SQLITE_CONFIG_LOG, &logCallback, nullptr );
#endif
}

Connection::DisableForeignKeyContext::DisableForeignKeyContext( Connection* conn )
    : m_conn( conn )
{
    m_conn->setForeignKeyEnabled( false );
}

Connection::DisableForeignKeyContext::~DisableForeignKeyContext()
{
    m_conn->setForeignKeyEnabled( true );
}

Connection::Context::~Context()
{
    releaseHandle();
}

Connection::Handle Connection::Context::handle()
{
    assert( m_handle != nullptr );
    return m_handle;
}

bool Connection::Context::isOpened( Type t )
{
    UNUSED_IN_RELEASE( t );

    if ( m_handle == nullptr )
        return false;
    switch ( m_type )
    {
    case Type::None:
        assert( !"Context type can't be none if a handle is available" );
        return false;
    case Type::Write:
    {
        /*
         * If a write context is already opened, it has an exclusive access and can
         * be used to execute read requests
         */
        return true;
    }
    case Type::Read:
    {
        /*
         * We can't open a write context if a read context is created, nor can we
         * create a read context if a write context is created.
         * The only configuration we support is to recursively create a context of the
         * same type.
         */
        assert( t == Type::Read );
        return true;
    }
    default:
        assert( !"Invalid context type provided" );
        return false;
    }
}

void Connection::Context::connect( Connection* c, Type t )
{
    assert( m_handle == nullptr );
    m_handle = c->handle();
    m_type = t;
    assert( m_handle != nullptr );
    m_owning = true;
}

void Connection::Context::releaseHandle()
{
    /*
     * We don't want to unset the current thread's context when destroying
     * a default constructed Context
     */
    if ( m_owning == false )
        return;
    assert( m_handle != nullptr );
    m_handle = nullptr;
    m_type = Type::None;
    m_owning = false;
}

Connection::Context::Context( Context&& ctx ) noexcept
{
    *this = std::move( ctx );
}

Connection::Context& Connection::Context::operator=( Context&& ctx ) noexcept
{
    m_owning = ctx.m_owning;
    ctx.m_owning = false;
    return *this;
}

Connection::ReadContext::ReadContext( Connection* c )
    : m_lock( c->m_readLock )
{
    connect( c, Type::Read );
}

Connection::WriteContext::WriteContext( Connection* c )
    : m_lock( c->m_writeLock )
{
    connect( c, Type::Write );
}

void Connection::WriteContext::unlock()
{
    releaseHandle();
    m_lock.unlock();
}

Connection::PriorityContext::PriorityContext( Connection* c )
    : m_lock( c->m_priorityLock )
{
}

}

}
