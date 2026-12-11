package nextflow.lakefs

import nextflow.Session
import spock.lang.Specification

class LakeFSObserverFactorySpec extends Specification {

    def 'should register no observer when neither autoCommit nor autoCommitWorkDir is enabled'() {
        given:
        def factory = new LakeFSObserverFactory()
        def session = Mock(Session) { getConfig() >> [lakefs: [apiUrl: 'http://localhost:8000/api/v1/', autoCommitWorkDir: false]] }

        expect:
        factory.create(session).isEmpty()
    }

    def 'should register an observer by default: the work directory is committed unless switched off'() {
        given:
        def factory = new LakeFSObserverFactory()
        def session = Mock(Session) { getConfig() >> config }

        when:
        def observers = factory.create(session)

        then:
        observers.size() == 1
        !(observers[0] as LakeFSObserver).commitOutputDir
        (observers[0] as LakeFSObserver).commitWorkDir

        where:
        config << [[lakefs: [apiUrl: 'http://localhost:8000/api/v1/']], [:]]
    }

    def 'the two options are passed to the observer separately'() {
        given:
        def factory = new LakeFSObserverFactory()
        def session = Mock(Session) { getConfig() >> [lakefs: [autoCommit: true, autoCommitWorkDir: false]] }

        when:
        def observer = factory.create(session)[0] as LakeFSObserver

        then:
        observer.commitOutputDir
        !observer.commitWorkDir
    }

    def 'should register a LakeFSObserver when lakefs.autoCommit is enabled'() {
        given:
        def factory = new LakeFSObserverFactory()
        def session = Mock(Session) { getConfig() >> [lakefs: [apiUrl: 'http://localhost:8000/api/v1/', autoCommit: true]] }

        when:
        def observers = factory.create(session)

        then:
        observers.size() == 1
        observers[0] instanceof LakeFSObserver
    }
}
